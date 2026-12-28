package com.example.medgemmatest;

import android.Manifest;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.example.medgemmatest.databinding.ActivitySmokeTestBinding;
import com.google.ai.edge.litertlm.Backend;
import com.google.ai.edge.litertlm.Conversation;
import com.google.ai.edge.litertlm.Engine;
import com.google.ai.edge.litertlm.EngineConfig;
import com.google.ai.edge.litertlm.Message;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class SmokeTestActivity extends AppCompatActivity {

    private static final String DEFAULT_MODEL_PATH =
            "/storage/emulated/0/MedGemmaTest/medgemma-2-e4b-it.litertlm";
    private static final String SMOKE_PROMPT = "Reply with one word: OK";
    private static final int COPY_BUFFER_BYTES = 1024 * 1024;
    private static final int REQUEST_STORAGE_CODE = 1001;

    private ActivitySmokeTestBinding binding;
    private final ExecutorService workerExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean isBusy = new AtomicBoolean(false);

    private volatile Engine engine;
    private volatile Conversation conversation;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivitySmokeTestBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        if (binding.etModelPath.getText() == null || binding.etModelPath.getText().toString().trim().isEmpty()) {
            binding.etModelPath.setText(DEFAULT_MODEL_PATH);
        }

        binding.btnCheckFile.setOnClickListener(v -> {
            requestStoragePermissionsIfNeeded();
            inspectModelFile();
        });

        binding.btnCopyPrivate.setOnClickListener(v -> startCopyToPrivateDir());
        binding.btnInitEngine.setOnClickListener(v -> startEngineInitialization());
        binding.btnRunSmoke.setOnClickListener(v -> startSmokePrompt());
        binding.btnCloseEngine.setOnClickListener(v -> closeResourcesAsync(true));

        requestStoragePermissionsIfNeeded();
        inspectModelFile();
    }

    private void requestStoragePermissionsIfNeeded() {
        List<String> needed = new ArrayList<>();
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                    != PackageManager.PERMISSION_GRANTED) {
                needed.add(Manifest.permission.READ_EXTERNAL_STORAGE);
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            String[] mediaPerms = new String[]{
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO,
                    Manifest.permission.READ_MEDIA_AUDIO
            };
            for (String perm : mediaPerms) {
                if (ContextCompat.checkSelfPermission(this, perm)
                        != PackageManager.PERMISSION_GRANTED) {
                    needed.add(perm);
                }
            }
        }
        if (!needed.isEmpty()) {
            ActivityCompat.requestPermissions(this, needed.toArray(new String[0]), REQUEST_STORAGE_CODE);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQUEST_STORAGE_CODE) {
            boolean granted = grantResults.length > 0;
            for (int res : grantResults) {
                if (res != PackageManager.PERMISSION_GRANTED) {
                    granted = false;
                    break;
                }
            }
            appendLog("Запрос разрешений завершён: granted=" + granted);
            inspectModelFile();
        }
    }

    private String currentModelPath() {
        if (binding.etModelPath.getText() == null) {
            return DEFAULT_MODEL_PATH;
        }
        String raw = binding.etModelPath.getText().toString().trim();
        return raw.isEmpty() ? DEFAULT_MODEL_PATH : raw;
    }

    private Backend selectedBackend() {
        return binding.rbGpu.isChecked() ? Backend.GPU() : Backend.CPU();
    }

    private File inspectModelFile() {
        String path = currentModelPath();
        File file = new File(path);
        boolean exists = file.exists();
        boolean isFile = file.isFile();
        boolean canRead = file.canRead();
        long length = (exists && isFile) ? file.length() : -1L;
        appendLog("Файл: " + path + " | exists=" + exists + " | isFile=" + isFile + " | canRead=" + canRead + " | bytes=" + length);
        return file;
    }

    private void startCopyToPrivateDir() {
        if (!isBusy.compareAndSet(false, true)) {
            appendLog("Операция уже выполняется, дождитесь завершения.");
            return;
        }
        final String sourcePath = currentModelPath();
        setControlsEnabled(true);
        appendLog("Копирование из " + sourcePath + " в приватную папку...");

        workerExecutor.execute(() -> {
            try {
                File srcFile = new File(sourcePath);
                if (!srcFile.exists() || !srcFile.isFile() || !srcFile.canRead()) {
                    appendLog("ОШИБКА копирования: исходный файл недоступен для чтения (canRead=" + srcFile.canRead() + ").");
                    return;
                }
                File modelsDir = new File(getExternalFilesDir("models"), "");
                if (!modelsDir.exists() && !modelsDir.mkdirs()) {
                    appendLog("ОШИБКА копирования: не удалось создать каталог моделей.");
                    return;
                }
                File dstFile = new File(modelsDir, srcFile.getName());
                long startMs = SystemClock.elapsedRealtime();
                long copiedBytes = 0L;

                try (FileInputStream input = new FileInputStream(srcFile);
                     FileOutputStream output = new FileOutputStream(dstFile)) {
                    byte[] buffer = new byte[COPY_BUFFER_BYTES];
                    int read;
                    while ((read = input.read(buffer)) > 0) {
                        output.write(buffer, 0, read);
                        copiedBytes += read;
                    }
                    output.flush();
                }

                long elapsedMs = SystemClock.elapsedRealtime() - startMs;
                appendLog("Скопировано " + copiedBytes + " байт за " + elapsedMs + " мс в " + dstFile.getAbsolutePath());
                runOnUiThread(() -> binding.etModelPath.setText(dstFile.getAbsolutePath()));
            } catch (Throwable t) {
                appendLog("ИСКЛЮЧЕНИЕ при копировании: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            } finally {
                isBusy.set(false);
                runOnUiThread(() -> setControlsEnabled(false));
            }
        });
    }

    private void startEngineInitialization() {
        if (!isBusy.compareAndSet(false, true)) {
            appendLog("Операция уже выполняется, дождитесь завершения.");
            return;
        }
        final String modelPath = currentModelPath();
        final Backend backend = selectedBackend();
        setControlsEnabled(true);
        appendLog("Старт Init Engine: path=" + modelPath + ", backend=" + backend);

        workerExecutor.execute(() -> {
            try {
                closeResourcesInternal();

                File file = new File(modelPath);
                if (!file.exists() || !file.isFile() || !file.canRead()) {
                    appendLog("ОШИБКА: файл не найден или не читается (exists=" + file.exists() + ", canRead=" + file.canRead() + ").");
                    return;
                }

                long t0 = SystemClock.elapsedRealtime();
                EngineConfig config = new EngineConfig(modelPath, backend);
                Engine newEngine = new Engine(config);
                newEngine.initialize();
                Conversation newConversation = newEngine.createConversation();
                long initMs = SystemClock.elapsedRealtime() - t0;

                engine = newEngine;
                conversation = newConversation;
                appendLog("Engine инициализирован за " + initMs + " мс.");
            } catch (Throwable t) {
                closeResourcesInternal();
                appendLog("ОШИБКА Init Engine: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            } finally {
                isBusy.set(false);
                runOnUiThread(() -> setControlsEnabled(false));
            }
        });
    }

    private void startSmokePrompt() {
        if (!isBusy.compareAndSet(false, true)) {
            appendLog("Операция уже выполняется, дождитесь завершения.");
            return;
        }
        final Conversation activeConversation = conversation;
        if (activeConversation == null) {
            appendLog("ОШИБКА: Conversation не инициализирован. Сначала нажмите Init Engine.");
            isBusy.set(false);
            return;
        }

        setControlsEnabled(true);
        appendLog("Отправка smoke-запроса: \"" + SMOKE_PROMPT + "\"");

        workerExecutor.execute(() -> {
            try {
                long t0 = SystemClock.elapsedRealtime();
                Object response = activeConversation.sendMessage(Message.of(SMOKE_PROMPT));
                long elapsedMs = SystemClock.elapsedRealtime() - t0;
                appendLog("Ответ (" + elapsedMs + " мс): " + response);
            } catch (Throwable t) {
                appendLog("ОШИБКА smoke-теста: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            } finally {
                isBusy.set(false);
                runOnUiThread(() -> setControlsEnabled(false));
            }
        });
    }

    private void closeResourcesAsync(boolean updateUi) {
        if (!isBusy.compareAndSet(false, true)) {
            appendLog("Нельзя закрыть ресурсы во время активной задачи; дождитесь завершения.");
            return;
        }
        if (updateUi) {
            setControlsEnabled(true);
        }
        workerExecutor.execute(() -> {
            try {
                closeResourcesInternal();
                appendLog("Ресурсы Conversation и Engine закрыты.");
            } catch (Throwable t) {
                appendLog("ОШИБКА при закрытии ресурсов: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            } finally {
                isBusy.set(false);
                if (updateUi) {
                    runOnUiThread(() -> setControlsEnabled(false));
                }
            }
        });
    }

    private void closeResourcesInternal() {
        Conversation conv = conversation;
        conversation = null;
        if (conv != null) {
            try {
                conv.close();
            } catch (Throwable ignored) {
            }
        }

        Engine eng = engine;
        engine = null;
        if (eng != null) {
            try {
                eng.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private void setControlsEnabled(boolean busy) {
        boolean hasEngine = engine != null && conversation != null;
        binding.btnCheckFile.setEnabled(!busy);
        binding.btnCopyPrivate.setEnabled(!busy);
        binding.btnInitEngine.setEnabled(!busy);
        binding.rbCpu.setEnabled(!busy);
        binding.rbGpu.setEnabled(!busy);
        binding.etModelPath.setEnabled(!busy);
        binding.btnRunSmoke.setEnabled(!busy && hasEngine);
        binding.btnCloseEngine.setEnabled(!busy && hasEngine);
    }

    private void appendLog(String line) {
        runOnUiThread(() -> binding.tvLog.append(line + "\n"));
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        workerExecutor.execute(this::closeResourcesInternal);
        workerExecutor.shutdown();
    }
}
