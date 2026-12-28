package com.example.medgemmatest;

import android.Manifest;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.SystemClock;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.example.medgemmatest.databinding.ActivitySmokeTestBinding;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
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
    private static final int REQUEST_MANAGE_STORAGE_CODE = 1002;

    private ActivitySmokeTestBinding binding;
    private final ExecutorService workerExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean isBusy = new AtomicBoolean(false);
    private volatile boolean allFilesPromptShown = false;

    private volatile AutoCloseable engineRef;
    private volatile AutoCloseable conversationRef;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivitySmokeTestBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        if (binding.etModelPath.getText() == null
                || binding.etModelPath.getText().toString().trim().isEmpty()) {
            binding.etModelPath.setText(DEFAULT_MODEL_PATH);
        }

        binding.btnCheckFile.setOnClickListener(v -> {
            requestStoragePermissionsIfNeeded();
            File file = inspectModelFile();
            if (!file.canRead()) {
                openManageAllFilesAccessIfNeeded(true);
            }
        });

        binding.btnCopyPrivate.setOnClickListener(v -> startCopyToPrivateDir());
        binding.btnInitEngine.setOnClickListener(v -> startEngineInitialization());
        binding.btnRunSmoke.setOnClickListener(v -> startSmokePrompt());
        binding.btnCloseEngine.setOnClickListener(v -> closeResourcesAsync(true));

        requestStoragePermissionsIfNeeded();
        File initialFile = inspectModelFile();
        if (!initialFile.canRead()) {
            openManageAllFilesAccessIfNeeded(false);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (binding != null) {
            inspectModelFile();
        }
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
            ActivityCompat.requestPermissions(
                    this,
                    needed.toArray(new String[0]),
                    REQUEST_STORAGE_CODE
            );
        }
    }

    private boolean openManageAllFilesAccessIfNeeded(boolean force) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return false;
        }
        if (Environment.isExternalStorageManager()) {
            appendLog("MANAGE_EXTERNAL_STORAGE уже активен.");
            return false;
        }
        if (!force && allFilesPromptShown) {
            return false;
        }
        allFilesPromptShown = true;
        try {
            Intent intent = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION);
            intent.setData(Uri.parse("package:" + getPackageName()));
            appendLog("Открываю настройки 'Доступ ко всем файлам' для " + getPackageName() + "...");
            startActivityForResult(intent, REQUEST_MANAGE_STORAGE_CODE);
            return true;
        } catch (Throwable t) {
            try {
                Intent fallback = new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION);
                appendLog("Открываю общий экран 'Доступ ко всем файлам'...");
                startActivityForResult(fallback, REQUEST_MANAGE_STORAGE_CODE);
                return true;
            } catch (Throwable fallbackError) {
                appendLog(
                        "ОШИБКА открытия настроек доступа к файлам: "
                                + fallbackError.getClass().getSimpleName()
                                + ": " + fallbackError.getMessage()
                );
                return false;
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode,
            @NonNull String[] permissions,
            @NonNull int[] grantResults
    ) {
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
            File file = inspectModelFile();
            if (!file.canRead()) {
                openManageAllFilesAccessIfNeeded(false);
            }
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_MANAGE_STORAGE_CODE) {
            boolean isManager = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    && Environment.isExternalStorageManager();
            appendLog("Возврат из настроек доступа ко всем файлам: isExternalStorageManager=" + isManager);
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

    private String selectedBackendName() {
        return binding.rbGpu.isChecked() ? "GPU" : "CPU";
    }

    private File inspectModelFile() {
        String path = currentModelPath();
        File file = new File(path);
        boolean exists = file.exists();
        boolean isFile = file.isFile();
        boolean canRead = file.canRead();
        long length = (exists && isFile) ? file.length() : -1L;
        boolean isManager = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                && Environment.isExternalStorageManager();
        appendLog(
                "Файл: " + path
                        + " | exists=" + exists
                        + " | isFile=" + isFile
                        + " | canRead=" + canRead
                        + " | allFiles=" + isManager
                        + " | bytes=" + length
        );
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
                    appendLog(
                            "ОШИБКА копирования: исходный файл недоступен для чтения (canRead="
                                    + srcFile.canRead() + ")."
                    );
                    runOnUiThread(() -> openManageAllFilesAccessIfNeeded(true));
                    return;
                }
                File baseDir = getExternalFilesDir("models");
                File modelsDir = (baseDir != null) ? baseDir : new File(getFilesDir(), "models");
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
                appendLog(
                        "Скопировано " + copiedBytes + " байт за " + elapsedMs
                                + " мс в " + dstFile.getAbsolutePath()
                );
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
        final String backendName = selectedBackendName();
        setControlsEnabled(true);
        appendLog("Старт диагностики Init Engine: path=" + modelPath + ", backend=" + backendName);

        workerExecutor.execute(() -> {
            try {
                closeResourcesInternal();

                File file = new File(modelPath);
                if (!file.exists() || !file.isFile() || !file.canRead()) {
                    appendLog(
                            "ОШИБКА: файл не найден или не читается (exists="
                                    + file.exists() + ", canRead=" + file.canRead() + ")."
                    );
                    runOnUiThread(() -> openManageAllFilesAccessIfNeeded(true));
                    return;
                }

                long t0 = SystemClock.elapsedRealtime();
                dumpClassSummary("com.google.ai.edge.litertlm.Backend");
                dumpClassSummary("com.google.ai.edge.litertlm.EngineConfig");
                dumpClassSummary("com.google.ai.edge.litertlm.Engine");
                dumpClassSummary("com.google.ai.edge.litertlm.ConversationConfig");
                dumpClassSummary("com.google.ai.edge.litertlm.Message");
                long elapsedMs = SystemClock.elapsedRealtime() - t0;
                appendLog(
                        "Диагностика API 0.10.0 завершена за " + elapsedMs
                                + " мс. Ожидаем точные сигнатуры из лога GitHub Actions для привязки Engine."
                );
            } catch (Throwable t) {
                closeResourcesInternal();
                appendLog("ОШИБКА Init Engine: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            } finally {
                isBusy.set(false);
                runOnUiThread(() -> setControlsEnabled(false));
            }
        });
    }

    private void dumpClassSummary(String className) {
        try {
            Class<?> clazz = Class.forName(className);
            List<String> fields = new ArrayList<>();
            for (Field f : clazz.getDeclaredFields()) {
                fields.add(f.getType().getSimpleName() + " " + f.getName());
            }
            List<String> ctors = new ArrayList<>();
            for (Constructor<?> c : clazz.getDeclaredConstructors()) {
                ctors.add(formatParams(c.getParameterTypes()));
            }
            List<String> methods = new ArrayList<>();
            for (Method m : clazz.getDeclaredMethods()) {
                methods.add(m.getName() + "(" + formatParams(m.getParameterTypes()) + ")");
            }
            appendLog(
                    clazz.getSimpleName()
                            + " | fields=" + fields
                            + " | ctors=" + ctors
                            + " | methods=" + methods
            );
        } catch (Throwable t) {
            appendLog(className + " -> недоступен: " + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    private String formatParams(Class<?>[] params) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < params.length; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(params[i].getSimpleName());
        }
        return sb.toString();
    }

    private void startSmokePrompt() {
        if (!isBusy.compareAndSet(false, true)) {
            appendLog("Операция уже выполняется, дождитесь завершения.");
            return;
        }
        if (conversationRef == null) {
            appendLog(
                    "Smoke-запрос \"" + SMOKE_PROMPT
                            + "\" отложен: сначала привяжите сигнатуры Engine/Conversation из лога javap."
            );
            isBusy.set(false);
            runOnUiThread(() -> setControlsEnabled(false));
            return;
        }
        isBusy.set(false);
        runOnUiThread(() -> setControlsEnabled(false));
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
                appendLog("Ресурсы закрыты.");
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
        AutoCloseable conv = conversationRef;
        conversationRef = null;
        closeQuietly(conv);

        AutoCloseable eng = engineRef;
        engineRef = null;
        closeQuietly(eng);
    }

    private void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (Throwable ignored) {
        }
    }

    private void setControlsEnabled(boolean busy) {
        boolean hasEngine = engineRef != null && conversationRef != null;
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
        workerExecutor.execute(() -> {
            closeResourcesInternal();
            if (workerExecutor instanceof Closeable) {
                try {
                    ((Closeable) workerExecutor).close();
                } catch (Throwable ignored) {
                }
            }
        });
        workerExecutor.shutdown();
    }
}
