package com.example.medgemmatest

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.medgemmatest.databinding.ActivitySmokeTestBinding
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class SmokeTestActivity : AppCompatActivity() {

    companion object {
        private const val DEFAULT_MODEL_PATH =
            "/storage/emulated/0/MedGemmaTest/medgemma-2-e4b-it.litertlm"
        private const val SMOKE_PROMPT = "Reply with one word: OK"
        private const val COPY_BUFFER_BYTES = 1024 * 1024
        private const val REQUEST_STORAGE_CODE = 1001
    }

    private lateinit var binding: ActivitySmokeTestBinding
    private val workerExecutor = Executors.newSingleThreadExecutor()
    private val isBusy = AtomicBoolean(false)

    @Volatile
    private var engine: Engine? = null

    @Volatile
    private var conversation: Conversation? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySmokeTestBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (binding.etModelPath.text.isNullOrBlank()) {
            binding.etModelPath.setText(DEFAULT_MODEL_PATH)
        }

        binding.btnCheckFile.setOnClickListener {
            requestStoragePermissionsIfNeeded()
            inspectModelFile()
        }

        binding.btnCopyPrivate.setOnClickListener {
            startCopyToPrivateDir()
        }

        binding.btnInitEngine.setOnClickListener {
            startEngineInitialization()
        }

        binding.btnRunSmoke.setOnClickListener {
            startSmokePrompt()
        }

        binding.btnCloseEngine.setOnClickListener {
            closeResourcesAsync(updateUi = true)
        }

        requestStoragePermissionsIfNeeded()
        inspectModelFile()
    }

    private fun requestStoragePermissionsIfNeeded() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val mediaPerms = listOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_AUDIO
            )
            mediaPerms.forEach { perm ->
                if (ContextCompat.checkSelfPermission(this, perm)
                    != PackageManager.PERMISSION_GRANTED
                ) {
                    needed.add(perm)
                }
            }
        }
        if (needed.isNotEmpty()) {
            ActivityCompat.requestPermissions(
                this,
                needed.toTypedArray(),
                REQUEST_STORAGE_CODE
            )
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_STORAGE_CODE) {
            val granted = grantResults.isNotEmpty() &&
                grantResults.all { it == PackageManager.PERMISSION_GRANTED }
            appendLog("Запрос разрешений завершён: granted=$granted")
            inspectModelFile()
        }
    }

    private fun currentModelPath(): String {
        val raw = binding.etModelPath.text?.toString()?.trim().orEmpty()
        return raw.ifEmpty { DEFAULT_MODEL_PATH }
    }

    private fun selectedBackend(): Backend {
        return if (binding.rbGpu.isChecked) Backend.GPU() else Backend.CPU()
    }

    private fun inspectModelFile(): File {
        val path = currentModelPath()
        val file = File(path)
        val exists = file.exists()
        val isFile = file.isFile
        val canRead = file.canRead()
        val length = if (exists && isFile) file.length() else -1L
        appendLog(
            "Файл: $path | exists=$exists | isFile=$isFile | canRead=$canRead | bytes=$length"
        )
        return file
    }

    private fun startCopyToPrivateDir() {
        if (!isBusy.compareAndSet(false, true)) {
            appendLog("Операция уже выполняется, дождитесь завершения.")
            return
        }
        val sourcePath = currentModelPath()
        setControlsEnabled(busy = true)
        appendLog("Копирование из $sourcePath в приватную папку...")

        workerExecutor.execute {
            try {
                val srcFile = File(sourcePath)
                if (!srcFile.exists() || !srcFile.isFile || !srcFile.canRead()) {
                    appendLog(
                        "ОШИБКА копирования: исходный файл недоступен для чтения (canRead=${srcFile.canRead()})."
                    )
                    return@execute
                }
                val modelsDir = File(getExternalFilesDir("models"), "").apply {
                    if (!exists()) mkdirs()
                }
                val dstFile = File(modelsDir, srcFile.name)
                val startMs = SystemClock.elapsedRealtime()
                var copiedBytes = 0L

                FileInputStream(srcFile).use { input ->
                    FileOutputStream(dstFile).use { output ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            copiedBytes += read
                        }
                        output.flush()
                    }
                }
                val elapsedMs = SystemClock.elapsedRealtime() - startMs
                appendLog(
                    "Скопировано $copiedBytes байт за ${elapsedMs} мс в ${dstFile.absolutePath}"
                )
                runOnUiThread {
                    binding.etModelPath.setText(dstFile.absolutePath)
                }
            } catch (t: Throwable) {
                appendLog("ИСКЛЮЧЕНИЕ при копировании: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                isBusy.set(false)
                runOnUiThread {
                    setControlsEnabled(busy = false)
                }
            }
        }
    }

    private fun startEngineInitialization() {
        if (!isBusy.compareAndSet(false, true)) {
            appendLog("Операция уже выполняется, дождитесь завершения.")
            return
        }
        val modelPath = currentModelPath()
        val backend = selectedBackend()
        setControlsEnabled(busy = true)
        appendLog("Старт Init Engine: path=$modelPath, backend=$backend")

        workerExecutor.execute {
            try {
                closeResourcesInternal()

                val file = File(modelPath)
                if (!file.exists() || !file.isFile || !file.canRead()) {
                    appendLog(
                        "ОШИБКА: файл не найден или не читается (exists=${file.exists()}, canRead=${file.canRead()}). Попробуйте 'В приватную папку'."
                    )
                    return@execute
                }

                val t0 = SystemClock.elapsedRealtime()
                val config = EngineConfig(
                    modelPath = modelPath,
                    backend = backend
                )
                val newEngine = Engine(config)
                newEngine.initialize()
                val newConversation = newEngine.createConversation()
                val initMs = SystemClock.elapsedRealtime() - t0

                engine = newEngine
                conversation = newConversation
                appendLog("Engine инициализирован за ${initMs} мс.")
            } catch (t: Throwable) {
                closeResourcesInternal()
                appendLog("ОШИБКА Init Engine: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                isBusy.set(false)
                runOnUiThread {
                    setControlsEnabled(busy = false)
                }
            }
        }
    }

    private fun startSmokePrompt() {
        if (!isBusy.compareAndSet(false, true)) {
            appendLog("Операция уже выполняется, дождитесь завершения.")
            return
        }
        val activeConversation = conversation
        if (activeConversation == null) {
            appendLog("ОШИБКА: Conversation не инициализирован. Сначала нажмите Init Engine.")
            isBusy.set(false)
            return
        }

        setControlsEnabled(busy = true)
        appendLog("Отправка smoke-запроса: \"$SMOKE_PROMPT\"")

        workerExecutor.execute {
            try {
                val t0 = SystemClock.elapsedRealtime()
                val response = activeConversation.sendMessage(Message.of(SMOKE_PROMPT))
                val elapsedMs = SystemClock.elapsedRealtime() - t0
                appendLog("Ответ (${elapsedMs} мс): ${response}")
            } catch (t: Throwable) {
                appendLog("ОШИБКА smoke-теста: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                isBusy.set(false)
                runOnUiThread {
                    setControlsEnabled(busy = false)
                }
            }
        }
    }

    private fun closeResourcesAsync(updateUi: Boolean) {
        if (!isBusy.compareAndSet(false, true)) {
            appendLog("Нельзя закрыть ресурсы во время активной задачи; дождитесь завершения.")
            return
        }
        if (updateUi) {
            setControlsEnabled(busy = true)
        }
        workerExecutor.execute {
            try {
                closeResourcesInternal()
                appendLog("Ресурсы Conversation и Engine закрыты.")
            } catch (t: Throwable) {
                appendLog("ОШИБКА при закрытии ресурсов: ${t.javaClass.simpleName}: ${t.message}")
            } finally {
                isBusy.set(false)
                if (updateUi) {
                    runOnUiThread {
                        setControlsEnabled(busy = false)
                    }
                }
            }
        }
    }

    private fun closeResourcesInternal() {
        val conv = conversation
        conversation = null
        if (conv != null) {
            try {
                conv.close()
            } catch (_: Throwable) {
            }
        }

        val eng = engine
        engine = null
        if (eng != null) {
            try {
                eng.close()
            } catch (_: Throwable) {
            }
        }
    }

    private fun setControlsEnabled(busy: Boolean) {
        val hasEngine = engine != null && conversation != null
        binding.btnCheckFile.isEnabled = !busy
        binding.btnCopyPrivate.isEnabled = !busy
        binding.btnInitEngine.isEnabled = !busy
        binding.rbCpu.isEnabled = !busy
        binding.rbGpu.isEnabled = !busy
        binding.etModelPath.isEnabled = !busy
        binding.btnRunSmoke.isEnabled = !busy && hasEngine
        binding.btnCloseEngine.isEnabled = !busy && hasEngine
    }

    private fun appendLog(line: String) {
        runOnUiThread {
            binding.tvLog.append("$line\n")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        workerExecutor.execute {
            closeResourcesInternal()
        }
        workerExecutor.shutdown()
    }
}
