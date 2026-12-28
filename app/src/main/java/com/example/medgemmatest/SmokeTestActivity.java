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
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

public class SmokeTestActivity extends AppCompatActivity {

    private static final String DEFAULT_MODEL_PATH =
            "/storage/emulated/0/MedGemmaTest/medgemma-4-e2b-test.litertlm";
    private static final String SMOKE_PROMPT = "Reply with one word: OK";
    private static final int COPY_BUFFER_BYTES = 1024 * 1024;
    private static final int REQUEST_STORAGE_CODE = 1001;
    private static final int REQUEST_MANAGE_STORAGE_CODE = 1002;

    private ActivitySmokeTestBinding binding;
    private final ExecutorService workerExecutor = Executors.newSingleThreadExecutor();
    private final AtomicBoolean isBusy = new AtomicBoolean(false);
    private volatile boolean allFilesPromptShown = false;

    private volatile Object engineObj;
    private volatile Object conversationObj;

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
        setControlsEnabled(false);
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
        appendLog("Старт Init Engine: path=" + modelPath + ", backend=" + backendName);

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

                File cacheDir = new File(getCacheDir(), "litertlm");
                if (!cacheDir.exists() && !cacheDir.mkdirs()) {
                    cacheDir = getCacheDir();
                }

                long t0 = SystemClock.elapsedRealtime();
                Object backend = resolveBackend(backendName);
                Object engineConfig = buildEngineConfig(modelPath, backend, cacheDir.getAbsolutePath());

                Class<?> engineClazz = Class.forName("com.google.ai.edge.litertlm.Engine");
                Constructor<?> engineCtor = engineClazz.getConstructor(
                        Class.forName("com.google.ai.edge.litertlm.EngineConfig")
                );
                Object newEngine = engineCtor.newInstance(engineConfig);

                Method initMethod = engineClazz.getMethod("initialize");
                initMethod.invoke(newEngine);

                Object convConfig = buildConversationConfig();
                Object newConversation = createConversation(engineClazz, newEngine, convConfig);

                long elapsedMs = SystemClock.elapsedRealtime() - t0;
                engineObj = newEngine;
                conversationObj = newConversation;
                appendLog("Engine инициализирован за " + elapsedMs + " мс (backend=" + backendName + ").");
                dumpConversationMethods(newConversation);
            } catch (Throwable t) {
                Throwable root = unwrap(t);
                closeResourcesInternal();
                appendLog("ОШИБКА Init Engine: " + root.getClass().getSimpleName() + ": " + root.getMessage());
            } finally {
                isBusy.set(false);
                runOnUiThread(() -> setControlsEnabled(false));
            }
        });
    }

    private Object resolveBackend(String backendName) throws Exception {
        Class<?> backendClazz = Class.forName("com.google.ai.edge.litertlm.Backend");
        String target = backendName.toUpperCase();

        for (Class<?> nested : backendClazz.getDeclaredClasses()) {
            if (nested.getSimpleName().equalsIgnoreCase(target)) {
                Field instanceField = findInstanceField(nested);
                if (instanceField != null) {
                    return instanceField.get(null);
                }
                Constructor<?> ctor = nested.getDeclaredConstructor();
                ctor.setAccessible(true);
                return ctor.newInstance();
            }
        }

        for (Field f : backendClazz.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getName().equalsIgnoreCase(target)) {
                f.setAccessible(true);
                return f.get(null);
            }
        }

        Constructor<?> ctor = backendClazz.getDeclaredConstructor(
                String.class,
                String.class,
                Class.forName("kotlin.jvm.internal.DefaultConstructorMarker")
        );
        ctor.setAccessible(true);
        return ctor.newInstance(target, null, null);
    }

    private Field findInstanceField(Class<?> clazz) {
        for (Field f : clazz.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) && f.getName().equals("INSTANCE")) {
                f.setAccessible(true);
                return f;
            }
        }
        return null;
    }

    private Object buildEngineConfig(String modelPath, Object backend, String cacheDir) throws Exception {
        Class<?> cfgClazz = Class.forName("com.google.ai.edge.litertlm.EngineConfig");
        Constructor<?> ctor = cfgClazz.getConstructor(
                String.class,
                Class.forName("com.google.ai.edge.litertlm.Backend"),
                Class.forName("com.google.ai.edge.litertlm.Backend"),
                Class.forName("com.google.ai.edge.litertlm.Backend"),
                Integer.class,
                String.class
        );
        return ctor.newInstance(modelPath, backend, null, null, null, cacheDir);
    }

    private Object buildConversationConfig() throws Exception {
        Class<?> convCfgClazz = Class.forName("com.google.ai.edge.litertlm.ConversationConfig");
        for (Constructor<?> ctor : convCfgClazz.getDeclaredConstructors()) {
            if (ctor.getParameterCount() == 0) {
                ctor.setAccessible(true);
                return ctor.newInstance();
            }
        }
        for (Method m : convCfgClazz.getDeclaredMethods()) {
            if (m.getName().startsWith("copy$default") && Modifier.isStatic(m.getModifiers())) {
                Class<?>[] p = m.getParameterTypes();
                Object[] args = new Object[p.length];
                args[0] = null;
                args[1] = false;
                args[2] = Collections.emptyList();
                args[3] = Collections.emptyList();
                args[4] = null;
                args[5] = null;
                args[6] = Collections.emptyList();
                int maskIdx = p.length - 2;
                int markerIdx = p.length - 1;
                if (maskIdx >= 0 && p[maskIdx] == int.class) {
                    args[maskIdx] = -1;
                }
                if (markerIdx >= 0) {
                    args[markerIdx] = null;
                }
                m.setAccessible(true);
                return m.invoke(null, args);
            }
        }
        throw new IllegalStateException("Не найден способ создать ConversationConfig");
    }

    private Object createConversation(Class<?> engineClazz, Object engine, Object convConfig) throws Exception {
        try {
            Method m = engineClazz.getMethod(
                    "createConversation",
                    Class.forName("com.google.ai.edge.litertlm.ConversationConfig")
            );
            return m.invoke(engine, convConfig);
        } catch (NoSuchMethodException ignored) {
            Method m = engineClazz.getMethod("createConversation");
            return m.invoke(engine);
        }
    }

    private void dumpConversationMethods(Object conversation) {
        if (conversation == null) {
            return;
        }
        Class<?> clazz = conversation.getClass();
        Method[] methods = clazz.getMethods();
        Arrays.sort(methods, Comparator.comparing(Method::getName)
                .thenComparingInt(Method::getParameterCount));

        StringBuilder sb = new StringBuilder();
        sb.append("Методы сессии (").append(clazz.getName()).append("):\n");
        for (Method m : methods) {
            if (m.getDeclaringClass() == Object.class) {
                continue;
            }
            sb.append("  - ").append(m.getReturnType().getSimpleName())
                    .append(" ").append(m.getName()).append("(");
            Class<?>[] params = m.getParameterTypes();
            for (int i = 0; i < params.length; i++) {
                if (i > 0) {
                    sb.append(", ");
                }
                sb.append(params[i].getSimpleName());
            }
            sb.append(")\n");
        }
        appendLog(sb.toString().trim());
    }

    private void startSmokePrompt() {
        if (!isBusy.compareAndSet(false, true)) {
            appendLog("Операция уже выполняется, дождитесь завершения.");
            return;
        }
        final Object activeConversation = conversationObj;
        if (activeConversation == null) {
            appendLog("ОШИБКА: Conversation не инициализирован. Сначала нажмите Init Engine.");
            isBusy.set(false);
            runOnUiThread(() -> setControlsEnabled(false));
            return;
        }

        setControlsEnabled(true);
        appendLog("Отправка smoke-запроса: \"" + SMOKE_PROMPT + "\"");

        workerExecutor.execute(() -> {
            try {
                long t0 = SystemClock.elapsedRealtime();
                Object response = invokeSendMessageSafely(activeConversation, SMOKE_PROMPT);
                long elapsedMs = SystemClock.elapsedRealtime() - t0;
                appendLog("Ответ (" + elapsedMs + " мс): " + formatResponse(response));
            } catch (Throwable t) {
                Throwable root = unwrap(t);
                appendLog("ОШИБКА smoke-теста: " + root.getClass().getSimpleName() + ": " + root.getMessage());
                dumpConversationMethods(activeConversation);
            } finally {
                isBusy.set(false);
                runOnUiThread(() -> setControlsEnabled(false));
            }
        });
    }

    private Object invokeSendMessageSafely(Object conversation, String prompt) throws Exception {
        Class<?> convClazz = conversation.getClass();
        Object builtMessage = tryBuildUserMessage(prompt);
        Map<?, ?> emptyMap = Collections.emptyMap();

        Method[] methods = convClazz.getMethods();
        Arrays.sort(methods, Comparator.comparing(Method::getName)
                .thenComparingInt(Method::getParameterCount));

        // 1. Актуальный 2-аргументный API LiteRT-LM: sendMessage(String/Message/Contents, Map)
        for (Method m : methods) {
            if (!m.getName().equals("sendMessage") || m.getParameterCount() != 2) {
                continue;
            }
            Class<?> p0 = m.getParameterTypes()[0];
            Class<?> p1 = m.getParameterTypes()[1];
            if (!Map.class.isAssignableFrom(p1)) {
                continue;
            }
            if (p0 == String.class || p0 == CharSequence.class) {
                m.setAccessible(true);
                appendLog("Вызов: " + describeMethod(m));
                return m.invoke(conversation, prompt, emptyMap);
            }
            if (builtMessage != null && p0.isAssignableFrom(builtMessage.getClass())) {
                m.setAccessible(true);
                appendLog("Вызов: " + describeMethod(m));
                return m.invoke(conversation, builtMessage, emptyMap);
            }
        }

        // 2. Совместимость с 1-аргументными перегрузками sendMessage
        if (builtMessage != null) {
            for (Method m : methods) {
                if (m.getName().equals("sendMessage") && m.getParameterCount() == 1
                        && m.getParameterTypes()[0].isAssignableFrom(builtMessage.getClass())) {
                    m.setAccessible(true);
                    appendLog("Вызов: " + describeMethod(m));
                    return m.invoke(conversation, builtMessage);
                }
            }
        }
        for (Method m : methods) {
            if (!m.getName().equals("sendMessage") || m.getParameterCount() != 1) {
                continue;
            }
            Class<?> paramType = m.getParameterTypes()[0];
            if (paramType == String.class || paramType == CharSequence.class) {
                m.setAccessible(true);
                appendLog("Вызов: " + describeMethod(m));
                return m.invoke(conversation, prompt);
            }
            if (List.class.isAssignableFrom(paramType) && builtMessage != null) {
                m.setAccessible(true);
                appendLog("Вызов: " + describeMethod(m) + " с [Message]");
                return m.invoke(conversation, Collections.singletonList(builtMessage));
            }
        }

        // 3. Альтернативные имена методов отправки сообщения
        String[] fallbackNames = {"generateResponse", "sendMessageBlocking", "send"};
        for (String name : fallbackNames) {
            for (Method m : methods) {
                if (!m.getName().equals(name)) {
                    continue;
                }
                Class<?>[] params = m.getParameterTypes();
                if (params.length == 2 && Map.class.isAssignableFrom(params[1])) {
                    if (params[0] == String.class || params[0] == CharSequence.class) {
                        m.setAccessible(true);
                        appendLog("Вызов фолбэка: " + describeMethod(m));
                        return m.invoke(conversation, prompt, emptyMap);
                    }
                    if (builtMessage != null && params[0].isAssignableFrom(builtMessage.getClass())) {
                        m.setAccessible(true);
                        appendLog("Вызов фолбэка: " + describeMethod(m));
                        return m.invoke(conversation, builtMessage, emptyMap);
                    }
                } else if (params.length == 1) {
                    if (params[0] == String.class || params[0] == CharSequence.class) {
                        m.setAccessible(true);
                        appendLog("Вызов фолбэка: " + describeMethod(m));
                        return m.invoke(conversation, prompt);
                    }
                    if (builtMessage != null && params[0].isAssignableFrom(builtMessage.getClass())) {
                        m.setAccessible(true);
                        appendLog("Вызов фолбэка: " + describeMethod(m));
                        return m.invoke(conversation, builtMessage);
                    }
                }
            }
        }

        throw new NoSuchMethodException(
                "Подходящий метод отправки сообщения не найден в " + convClazz.getName()
        );
    }

    private String formatResponse(Object response) {
        if (response == null) {
            return "null";
        }
        try {
            Method getText = response.getClass().getMethod("getText");
            Object text = getText.invoke(response);
            if (text != null) {
                return String.valueOf(text);
            }
        } catch (Throwable ignored) {
        }
        return String.valueOf(response);
    }

    private String describeMethod(Method m) {
        StringBuilder sb = new StringBuilder();
        sb.append(m.getName()).append("(");
        Class<?>[] params = m.getParameterTypes();
        for (int i = 0; i < params.length; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(params[i].getSimpleName());
        }
        sb.append(")");
        return sb.toString();
    }

    private Object tryBuildUserMessage(String text) {
        try {
            Class<?> msgClazz = Class.forName("com.google.ai.edge.litertlm.Message");
            for (Method m : msgClazz.getDeclaredMethods()) {
                if (Modifier.isStatic(m.getModifiers())
                        && m.getParameterCount() == 1
                        && m.getParameterTypes()[0] == String.class) {
                    m.setAccessible(true);
                    return m.invoke(null, text);
                }
            }
            try {
                Class<?> companionClazz = Class.forName("com.google.ai.edge.litertlm.Message$Companion");
                Field compField = msgClazz.getDeclaredField("Companion");
                compField.setAccessible(true);
                Object companion = compField.get(null);
                for (Method m : companionClazz.getDeclaredMethods()) {
                    if (m.getParameterCount() == 1 && m.getParameterTypes()[0] == String.class) {
                        m.setAccessible(true);
                        return m.invoke(companion, text);
                    }
                }
            } catch (Throwable ignored) {
            }
            for (Constructor<?> ctor : msgClazz.getDeclaredConstructors()) {
                if (ctor.getParameterCount() == 1 && ctor.getParameterTypes()[0] == String.class) {
                    ctor.setAccessible(true);
                    return ctor.newInstance(text);
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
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
        Object conv = conversationObj;
        conversationObj = null;
        closeQuietly(conv);

        Object eng = engineObj;
        engineObj = null;
        closeQuietly(eng);
    }

    private void closeQuietly(Object target) {
        if (target == null) {
            return;
        }
        try {
            if (target instanceof AutoCloseable) {
                ((AutoCloseable) target).close();
            } else {
                Method m = target.getClass().getMethod("close");
                m.invoke(target);
            }
        } catch (Throwable ignored) {
        }
    }

    private Throwable unwrap(Throwable t) {
        Throwable cur = t;
        while (cur.getCause() != null && cur != cur.getCause()) {
            cur = cur.getCause();
        }
        return cur;
    }

    private void setControlsEnabled(boolean busy) {
        boolean hasEngine = engineObj != null && conversationObj != null;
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
