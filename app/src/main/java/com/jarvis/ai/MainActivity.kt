package com.jarvis.ai

import android.app.*
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.*
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyStore
import java.util.UUID
import java.util.concurrent.Executors
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.runBlocking

/** Local encrypted settings. The AES key is non-exportable in Android Keystore. */
private class Secrets(private val a: Activity) {
    private val p = a.getSharedPreferences("jarvis_secure", 0)
    private fun key(): java.security.Key {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        ks.getKey("jarvis.aes.v1",null)?.let{return it}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run{
            init(KeyGenParameterSpec.Builder("jarvis.aes.v1",KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }
    private fun enc(s:String):String { if(s.isEmpty())return ""; val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(1,key());return Base64.encodeToString(c.iv+c.doFinal(s.toByteArray()),Base64.NO_WRAP) }
    private fun dec(s:String)=runCatching{val b=Base64.decode(s,Base64.NO_WRAP);val c=Cipher.getInstance("AES/GCM/NoPadding");c.init(2,key(),GCMParameterSpec(128,b.copyOfRange(0,12)));String(c.doFinal(b.copyOfRange(12,b.size)))}.getOrDefault("")
    var base:String get()=p.getString("base","https://api.openai.com/v1")!!;set(v){p.edit().putString("base",v.trim().trimEnd('/')).apply()}
    var model:String get()=p.getString("model","")!!;set(v){p.edit().putString("model",v.trim()).apply()}
    var token:String get()=dec(p.getString("token","")!!);set(v){p.edit().putString("token",enc(v.trim())).apply()}
    var githubOwner:String get()=p.getString("github_owner","Pruna98")!!;set(v){p.edit().putString("github_owner",v.trim()).apply()}
    var githubRepo:String get()=p.getString("github_repo","Jarvis-2.0")!!;set(v){p.edit().putString("github_repo",v.trim()).apply()}
    var githubToken:String get()=dec(p.getString("github_token","")!!);set(v){p.edit().putString("github_token",enc(v.trim())).apply()}
    var githubBranch:String get()=p.getString("github_branch","jarvis-agent")!!;set(v){p.edit().putString("github_branch",v.trim()).apply()}
}

/** SQLite keeps chats and durable notes on-device. */
private class Memory(a:Activity):SQLiteOpenHelper(a,"jarvis.db",null,1){
    override fun onCreate(d:SQLiteDatabase){d.execSQL("CREATE TABLE chat(id INTEGER PRIMARY KEY,role TEXT,body TEXT,ts INTEGER)");d.execSQL("CREATE TABLE notes(id INTEGER PRIMARY KEY,tag TEXT,body TEXT,ts INTEGER)")}
    override fun onUpgrade(d:SQLiteDatabase,o:Int,n:Int){}
    fun add(role:String,s:String){writableDatabase.execSQL("INSERT INTO chat(role,body,ts) VALUES(?,?,?)",arrayOf(role,s,System.currentTimeMillis()))}
    fun history():JSONArray {val a=JSONArray();readableDatabase.rawQuery("SELECT role,body FROM chat ORDER BY id DESC LIMIT 16",null).use{c->val rows=mutableListOf<Pair<String,String>>();while(c.moveToNext())rows.add(c.getString(0) to c.getString(1));rows.asReversed().forEach{a.put(JSONObject().put("role",it.first).put("content",it.second))}};return a}
    fun save(tag:String,s:String){writableDatabase.execSQL("INSERT INTO notes(tag,body,ts) VALUES(?,?,?)",arrayOf(tag.take(60),s,System.currentTimeMillis()))}
    fun find(q:String):String{val out=mutableListOf<String>();readableDatabase.rawQuery("SELECT tag,body FROM notes WHERE body LIKE ? OR tag LIKE ? ORDER BY id DESC LIMIT 15",arrayOf("%$q%","%$q%")).use{c->while(c.moveToNext())out.add("[${c.getString(0)}] ${c.getString(1)}")};return out.joinToString("\n").ifBlank{"Ничего не найдено."}}
}

/** Canonical-path confined workspace; every overwritten file gets a backup. */
private class Workspace(a:Activity){
    val root=File(a.filesDir,"workspace").apply{mkdirs()}
    private val backup=File(a.filesDir,"workspace-backups").apply{mkdirs()}
    private fun file(p:String):File{require(WorkspaceFiles.allowed(p)){"Путь недоступен"};val f=File(root,p).canonicalFile;require(f.path.startsWith(root.canonicalPath+File.separator)||f==root){"Запрещён выход за пределы workspace"};require(WorkspaceFiles.allowed(f.relativeTo(root.canonicalFile).invariantSeparatorsPath.ifBlank{"."})){"Путь недоступен"};return f}
    fun ls(p:String=".")= (if(p==".")root else file(p)).listFiles().orEmpty().filter{runCatching{file(it.relativeTo(root).invariantSeparatorsPath)}.isSuccess}.take(250).joinToString("\n"){(if(it.isDirectory)"DIR  " else "FILE ")+it.name}
    fun read(p:String):String{val f=file(p);require(f.isFile&&f.length()<262144){"Файл отсутствует или больше 256 КБ"};return f.readText()}
    @Synchronized fun write(p:String,s:String):String{require(s.length<=524288){"Лимит файла 512 КБ"};val f=file(p);f.parentFile?.mkdirs();if(f.exists())f.copyTo(File(backup,"${System.currentTimeMillis()}-${UUID.randomUUID()}-${f.name}"));val t=File(f.parentFile,f.name+".tmp");try{t.outputStream().buffered().use{it.write(s.toByteArray(Charsets.UTF_8));it.flush()};try{Files.move(t.toPath(),f.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)}catch(_:java.nio.file.AtomicMoveNotSupportedException){Files.move(t.toPath(),f.toPath(),StandardCopyOption.REPLACE_EXISTING)}}catch(e:Exception){t.delete();throw e};return "Файл сохранён: $p; резервная копия создана при перезаписи."}
    fun search(q:String):String{require(q.isNotBlank());val h=mutableListOf<String>();root.walkTopDown().onEnter{runCatching{file(it.relativeTo(root).invariantSeparatorsPath.ifBlank{"."})}.isSuccess}.filter{it.isFile&&it.length()<262144&&runCatching{file(it.relativeTo(root).invariantSeparatorsPath)}.isSuccess}.take(800).forEach{f->runCatching{f.useLines{ls->ls.forEachIndexed{i,l->if(l.contains(q,true)&&h.size<80)h.add("${f.relativeTo(root)}:${i+1}: ${l.take(240)}")}}}};return h.joinToString("\n").ifBlank{"Совпадений нет."}}
}

/** Build diagnostics and a bounded runner. The app does not bundle an Android toolchain yet. */
private class Builder(private val w:Workspace){
    fun status():String{
        val sdk=listOf(System.getenv("ANDROID_HOME"),System.getenv("ANDROID_SDK_ROOT"),File(w.root,"android-sdk").absolutePath).filterNotNull().firstOrNull{File(it,"platforms").isDirectory}
        val gradle=File(w.root,"gradlew")
        return "Workspace: ${w.root}\nAndroid SDK: ${sdk?: "не найден"}\nGradle wrapper: ${if(gradle.isFile)"есть" else "нет"}\nJava runtime: ${System.getProperty("java.version")}\nOn-device toolchain: не установлен. Для локальной Android-сборки нужны совместимые Android JDK/Gradle/SDK и Android-совместимые build tools."
    }
    fun build(task:String):String = BuildProcessRunner().run(w.root, task)
}

/** OpenAI-compatible provider with bounded tool loop and no secret logging. */
private class Agent(private val a:Activity,private val s:Secrets,private val m:Memory,private val w:Workspace,private val b:Builder){
    private fun schema(name:String,desc:String,props:JSONObject,req:List<String> = emptyList())=JSONObject().put("type","function").put("function",JSONObject().put("name",name).put("description",desc).put("parameters",JSONObject().put("type","object").put("properties",props).put("required",JSONArray(req)).put("additionalProperties",false)))
    private fun github()=GitHubProjectClient(s.githubOwner,s.githubRepo,s.githubToken,s.githubBranch)
    private val tools=JSONArray().apply{
        put(schema("workspace_list","Список файлов workspace",JSONObject().put("path",JSONObject().put("type","string"))))
        put(schema("file_read","Чтение файла workspace",JSONObject().put("path",JSONObject().put("type","string")),listOf("path")))
        put(schema("file_write","Запись файла с резервной копией",JSONObject().put("path",JSONObject().put("type","string")).put("content",JSONObject().put("type","string")),listOf("path","content")))
        put(schema("file_search","Поиск по текстам файлов",JSONObject().put("query",JSONObject().put("type","string")),listOf("query")))
        put(schema("memory_save","Сохранить заметку в локальную память",JSONObject().put("tag",JSONObject().put("type","string")).put("content",JSONObject().put("type","string")),listOf("tag","content")))
        put(schema("memory_search","Поиск в локальной памяти",JSONObject().put("query",JSONObject().put("type","string")),listOf("query")))
        put(schema("build_status","Проверить инструменты Android-сборки",JSONObject()))
        put(schema("build_project","Запустить разрешённую локальную Gradle-задачу",JSONObject().put("task",JSONObject().put("type","string").put("enum",JSONArray(listOf("assembleDebug","assembleRelease","testDebugUnitTest","lintDebug")))),listOf("task")))
        put(schema("github_status","Проверить подключение к исходному GitHub-репозиторию",JSONObject()))
        put(schema("github_list_files","Получить дерево исходного проекта",JSONObject().put("ref",JSONObject().put("type","string"))))
        put(schema("github_read_file","Прочитать файл настоящего GitHub-репозитория",JSONObject().put("path",JSONObject().put("type","string")).put("ref",JSONObject().put("type","string")),listOf("path")))
        val fileSchema=JSONObject().put("type","object").put("properties",JSONObject()
            .put("path",JSONObject().put("type","string")).put("content",JSONObject().put("type","string")))
            .put("required",JSONArray(listOf("path","content"))).put("additionalProperties",false)
        put(schema("github_apply_patch","Атомарно записать до 20 полных файлов в отдельную ветку GitHub; никогда не изменяет main",JSONObject()
            .put("message",JSONObject().put("type","string"))
            .put("files",JSONObject().put("type","array").put("minItems",1).put("maxItems",20).put("items",fileSchema)),listOf("message","files")))
        put(schema("github_latest_build","Проверить последний CI-запуск и доступные артефакты рабочей ветки",JSONObject()))
        put(schema("github_install_latest_release","Скачать последний успешно собранный Release APK, проверить package ID, версию и подпись, затем передать Android установщику с обязательным подтверждением пользователя",JSONObject()))
    }
    private fun call(msg:JSONArray):JSONObject{
        val u=s.base.trimEnd('/')+"/chat/completions";require(u.startsWith("https://")) { "Разрешены только HTTPS endpoint-адреса." }
        val c=URL(u).openConnection() as HttpURLConnection;c.requestMethod="POST";c.connectTimeout=20000;c.readTimeout=120000;c.doOutput=true;c.setRequestProperty("Content-Type","application/json");c.setRequestProperty("Authorization","Bearer ${s.token}")
        try{val body=JSONObject().put("model",s.model).put("messages",msg).put("tools",tools).put("tool_choice","auto").put("temperature",0.2);c.outputStream.use{it.write(body.toString().toByteArray())};val code=c.responseCode;val text=(if(code in 200..299)c.inputStream else c.errorStream).bufferedReader().use{it.readText()};if(code !in 200..299)error("HTTP $code: "+runCatching{JSONObject(text).optJSONObject("error")?.optString("message")}.getOrNull().orEmpty().take(400));return JSONObject(text)}finally{c.disconnect()}
    }
    var taskPhase: ((TaskState.Phase) -> Unit)? = null
    private fun approve(title: String, detail: String): Boolean {
        taskPhase?.invoke(TaskState.Phase.WAITING_APPROVAL)
        val accepted = ToolApprovalGate.request(a, title, detail)
        taskPhase?.invoke(if (accepted) TaskState.Phase.RUNNING else TaskState.Phase.CANCELLED)
        if (!accepted) throw ToolDenied()
        return true
    }
    private fun execute(n:String,x:JSONObject):String=when(n){
        "workspace_list"->w.ls(x.optString("path","."))
        "file_read"->w.read(x.getString("path"))
        "file_write"->{val path=x.getString("path");if(!approve("Подтверждение записи файла","Путь: "+path+"; размер: "+x.getString("content").length+" символов")) "Операция отменена или подтверждение не получено." else w.write(path,x.getString("content"))}
        "file_search"->w.search(x.getString("query"))
        "memory_save"->{m.save(x.getString("tag"),x.getString("content")); "Сохранено локально."}
        "memory_search"->m.find(x.getString("query"))
        "build_status"->b.status()
        "build_project"->{val task=x.getString("task");if(!approve("Подтверждение сборки","Gradle task: "+task+"; скрипты сборки могут выполнять код.")) "Сборка отменена или подтверждение не получено." else b.build(task)}
        "github_status"->github().status()
        "github_list_files"->github().listFiles(x.optString("ref",s.githubBranch))
        "github_read_file"->github().readFile(x.getString("path"),x.optString("ref",s.githubBranch))
        "github_apply_patch"->{val files=x.getJSONArray("files");val msg=x.getString("message");if(!approve("Подтверждение публикации изменений в GitHub","Репозиторий: ${s.githubOwner}/${s.githubRepo}\nВетка: ${s.githubBranch}\nФайлов: ${files.length()}\nИзменения попадут в отдельную ветку и запустят CI.")) "Публикация отменена или подтверждение не получено." else github().applyPatch(files,msg)}
        "github_latest_build"->github().latestBuild()
        "github_install_latest_release"->{if(!approve("Подтверждение обновления Джарвиса","Скачать Release APK из GitHub Actions, проверить его подпись и передать Android PackageInstaller. Установка потребует подтверждения Android.")) "Обновление отменено или подтверждение не получено." else {val apk=github().downloadReleaseApk(File(a.cacheDir,"jarvis-ci-apk"));AndroidUpdateInstaller.install(a,apk)}}
        else->"Неизвестный инструмент: $n"
    }
    suspend fun askLocal(text: String, models: LocalModelManager): String {
        val answer = LocalTools(::execute).run(text, models::generate)
        m.add("user", text); m.add("assistant", answer)
        return answer
    }
    fun ask(text:String):String{
        require(s.model.isNotBlank()&&s.token.isNotBlank()){"Сначала настройте endpoint, модель и API-ключ в настройках."}
        val msgs=JSONArray();msgs.put(0,JSONObject().put("role","system").put("content","Ты Джарвис 2.0. Отвечай на русском. Ты автономный инженер. Перед изменениями изучи реальные файлы GitHub-репозитория через github_list_files и github_read_file. Подготовь изменения, затем публикуй их только через github_apply_patch в отдельную ветку; main не изменяй. После публикации проверяй github_latest_build и исправляй ошибки по логам CI, которые пользователь может предоставить. Не называй задачу выполненной до успешного CI и проверки APK; сборка не доказывает работу на физическом устройстве. Локальные файлы workspace не являются исходным репозиторием. Произвольные shell-команды запрещены. Workspace: ${w.root}"))
        msgs.put(JSONObject().put("role","user").put("content",text))
        repeat(7){
            val msg=call(msgs).optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?:error("Некорректный ответ модели")
            val tc=msg.optJSONArray("tool_calls")
            if(tc==null||tc.length()==0){val answer=msg.optString("content","Пустой ответ модели");m.add("user",text);m.add("assistant",answer);return answer}
            msgs.put(JSONObject().put("role","assistant").put("content",msg.opt("content").takeUnless{it==JSONObject.NULL}).put("tool_calls",tc))
            for(i in 0 until tc.length()){val t=tc.getJSONObject(i);val f=t.getJSONObject("function");val args=runCatching{JSONObject(f.optString("arguments","{}"))}.getOrElse{JSONObject()};val result=runCatching{execute(f.getString("name"),args)}.getOrElse{if(it is ToolDenied)return it.message.orEmpty(); "TOOL_ERROR: ${it.message}"};msgs.put(JSONObject().put("role","tool").put("tool_call_id",t.optString("id")).put("content",SecretRedactor.redact(result).take(10000)))}
        }
        error("Достигнут предел 7 циклов инструментов. Разбейте задачу на части.")
    }
}

class MainActivity:Activity(){
    private lateinit var secrets:Secrets
    private lateinit var memory:Memory
    private lateinit var workspace:Workspace
    private lateinit var agent:Agent
    private lateinit var feed:LinearLayout
    private lateinit var entry:EditText
    private lateinit var localModels:LocalModelManager
    private lateinit var modelStore:LocalModelFileStore
    @Volatile private var localModelReady=false
    private val worker=Executors.newSingleThreadExecutor()
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        secrets = Secrets(this); memory = Memory(this); workspace = Workspace(this)
        agent = Agent(this, secrets, memory, workspace, Builder(workspace))
        localModels = LocalModelManager.create(applicationContext)
        modelStore = LocalModelFileStore(applicationContext)
        modelStore.cleanupInterruptedImport()
        ui()
        val manager = androidx.work.WorkManager.getInstance(this)
        downloadLive = manager.getWorkInfosForUniqueWorkLiveData(QwenDefault.JOB).also { it.observeForever(downloadObserver) }
        worker.execute {
            runCatching {
                runBlocking { localModels.initialize() }
                if (!loadStoredModel()) {
                    if (QwenDefault.file(this).isFile) {
                        runOnUiThread { line("Локальная модель", "Не удалось запустить установленную модель. /model — выбрать GGUF; /download — повторно проверить загрузку.") }
                    } else {
                        val jobs = manager.getWorkInfosForUniqueWork(QwenDefault.JOB).get()
                        if (jobs.isEmpty()) QwenDefault.enqueue(this)
                        runOnUiThread { line("Локальная модель", "Qwen3 загрузится по безлимитной сети. /model — выбрать свой GGUF; /download — возобновить загрузку.") }
                    }
                }
            }.onFailure { error ->
                runOnUiThread { if (!isDestroyed) line("Локальная модель", "Ошибка запуска: ${error.message}") }
            }
        }
    }

    private fun loadStoredModel(): Boolean {
        if (localModelReady) return true
        val model = modelStore.existing() ?: return false
        runBlocking { localModels.load(model) }
        localModelReady = true
        runOnUiThread { if (!isDestroyed) line("Локальная модель", "Qwen3 готова к работе без облака.") }
        return true
    }

    private var downloadLive: androidx.lifecycle.LiveData<List<androidx.work.WorkInfo>>? = null
    private var lastDownloadEvent: String? = null
    private val downloadObserver = androidx.lifecycle.Observer<List<androidx.work.WorkInfo>> { jobs ->
        val job = jobs.firstOrNull { !it.state.isFinished } ?: jobs.firstOrNull() ?: return@Observer
        val event = "${job.id}:${job.state}"
        if (event == lastDownloadEvent) return@Observer
        lastDownloadEvent = event
        when (job.state) {
            androidx.work.WorkInfo.State.SUCCEEDED -> if (!localModelReady) worker.execute {
                runCatching { loadStoredModel() }.onFailure { error ->
                    runOnUiThread { if (!isDestroyed) line("Локальная модель", "Файл скачан, но модель не запустилась: ${error.message}") }
                }
            }
            androidx.work.WorkInfo.State.FAILED -> line("Локальная модель", job.outputData.getString("error") ?: "Не удалось скачать модель.")
            else -> Unit
        }
    }
    private var latestRokidAnswer = ""
    private var rokidPanel: com.jarvis.ai.rokid.RokidPanel? = null
    private var rokidView: View? = null

    private fun toggleRokid(scroll: ScrollView) {
        val existing = rokidView
        if (existing != null && existing.parent != null) {
            rokidPanel?.shown(false)
            feed.removeView(existing)
            return
        }
        val panel = rokidPanel ?: com.jarvis.ai.rokid.RokidPanel(this).also { rokidPanel = it; it.setLatestAnswer(latestRokidAnswer) }
        val view = existing ?: panel.createView().also { rokidView = it }
        feed.addView(view, 0)
        panel.shown(true)
        scroll.post { scroll.smoothScrollTo(0, 0) }
    }

    override fun onStart() { super.onStart(); rokidPanel?.onStart() }
    override fun onStop() { rokidPanel?.onStop(); super.onStop() }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == com.jarvis.ai.rokid.RokidPanel.WIFI_PERMISSION) {
            rokidPanel?.onRequestPermissionsResult(requestCode, permissions, grantResults)
        }
    }

    private fun ui(){
        val root=LinearLayout(this).apply{orientation=1;setPadding(18,20,18,14);setBackgroundColor(0xFF10141D.toInt())}
        val head=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        head.addView(TextView(this).apply{text="ДЖАРВИС 2.0";textSize=22f;setTextColor(-1)})
        val scroll = ScrollView(this)
        head.addView(Button(this).apply {
            text = "Очки Rokid"
            isAllCaps = false
            setOnClickListener {
                toggleRokid(scroll)
            }
        })
        root.addView(head);root.addView(TextView(this).apply{text="Qwen3-8B GGUF • llama.cpp • локальная память • workspace";setTextColor(0xFF9EABC2.toInt());textSize=12f})
        feed=LinearLayout(this).apply{orientation=1};scroll.addView(feed);root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        val row=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
        entry=EditText(this).apply{hint="Команда Джарвису";setTextColor(-1);setHintTextColor(0xFF9EABC2.toInt());maxLines=4}
        row.addView(entry,LinearLayout.LayoutParams(0,-2,1f));row.addView(Button(this).apply{text="Отправить";setOnClickListener{send()}})
        root.addView(row);setContentView(root)
        root.setOnApplyWindowInsetsListener { view, insets ->
            val mask = android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()
            val edges = insets.getInsets(mask)
            val keyboard = insets.getInsets(android.view.WindowInsets.Type.ime())
            view.setPadding(18 + edges.left, 20 + edges.top, 18 + edges.right, 14 + maxOf(edges.bottom, keyboard.bottom))
            insets
        }
        root.requestApplyInsets()
    }
    private fun line(who:String,text:String):View{val v=TextView(this).apply{this.text="$who: $text";textSize=15f;setTextColor(-1);setPadding(12,10,12,10);setBackgroundColor(0xFF1B2432.toInt())};feed.addView(v,LinearLayout.LayoutParams(-1,-2).apply{bottomMargin=7});return v}
    private fun send() {
        val text = entry.text.toString().trim()
        if (text.isEmpty()) return
        entry.text.clear()
        when (text.lowercase()) {
            "/settings", "настройки" -> { settings(); return }
            "/model", "выбрать модель" -> { selectModel(); return }
            "/project" -> {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE); type = "application/zip"
                }, REQUEST_PROJECT)
                return
            }
            "/download" -> { QwenDefault.enqueue(this); line("Локальная модель", "Загрузка поставлена в очередь для безлимитной сети."); return }
        }
        val cloud = text.startsWith("/cloud ")
        line("Вы", text)
        val pending = line("Джарвис", if (cloud) "Облачный режим…" else "В очереди локальной Qwen…")
        worker.execute {
            var state = TaskState()
            fun report(phase: TaskState.Phase) {
                val next = state.transition(state.revision, phase)
                if (next != state) {
                    state = next
                    val label = when (phase) {
                        TaskState.Phase.RUNNING -> "Выполняется"
                        TaskState.Phase.WAITING_APPROVAL -> "Ждёт подтверждения"
                        TaskState.Phase.CANCELLED -> "Отменено"
                        else -> phase.name
                    }
                    runOnUiThread { if (!isDestroyed) (pending as? TextView)?.text = "Джарвис: $label" }
                }
            }
            report(TaskState.Phase.RUNNING)
            agent.taskPhase = ::report
            val result = runCatching {
                check(!isDestroyed) { "Экран закрыт." }
                when {
                    cloud -> agent.ask(text.removePrefix("/cloud ").trim())
                    localModelReady -> runBlocking { agent.askLocal(text, localModels) }
                    else -> "Локальная модель ещё не готова. /model — выбрать GGUF; /cloud запрос — отправить запрос облачной модели."
                }
            }
            agent.taskPhase = null
            report(if (result.isSuccess) TaskState.Phase.COMPLETED else TaskState.Phase.FAILED)
            val reply = result.getOrElse { "Ошибка: ${SecretRedactor.redact(it.message.orEmpty())}" }
            runOnUiThread { if (!isDestroyed) { feed.removeView(pending); line("Джарвис", reply); latestRokidAnswer = SecretRedactor.redact(reply); rokidPanel?.setLatestAnswer(latestRokidAnswer) } }
        }
    }
    private fun selectModel(){val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).apply{addCategory(Intent.CATEGORY_OPENABLE);type="application/octet-stream"};startActivityForResult(intent,REQUEST_MODEL)}
    @Deprecated("Legacy activity result is retained for compatibility with the current Activity-based UI")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?){
        if (requestCode == com.jarvis.ai.rokid.RokidPanel.EXPORT) {
            super.onActivityResult(requestCode, resultCode, data)
            rokidPanel?.onActivityResult(requestCode, resultCode, data)
            return
        }
        super.onActivityResult(requestCode,resultCode,data)
        if (requestCode == REQUEST_PROJECT && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            worker.execute {
                val result = runCatching { checkNotNull(contentResolver.openInputStream(uri)).use { WorkspaceFiles.importZip(it, workspace.root) } }
                runOnUiThread { if (!isDestroyed) line("Исходники", result.fold(
                    { "Загружено файлов: $it. Сборка и тесты ещё не запускались." },
                    { "Импорт не выполнен: ${it.message}" })) }
            }
            return
        }
        if(requestCode!=REQUEST_MODEL||resultCode!=RESULT_OK)return
        val uri=data?.data?:return
        val pending=line("Локальная модель","Проверяю GGUF, свободную память и SHA-256…")
        worker.execute{
            var imported:LocalModelFileStore.ImportedModel?=null
            val result=runCatching{
                val model=runBlocking{modelStore.import(uri)};imported=model
                runBlocking{localModels.load(model)};modelStore.confirm(model);model
            }.onFailure{
                imported?.let{model->runCatching{modelStore.rollback(model)}}
                runCatching{modelStore.cleanupInterruptedImport()}
            }
            localModelReady = result.isSuccess
            if (!localModelReady) runCatching { loadStoredModel() }
            runOnUiThread{
                feed.removeView(pending);val model=result.getOrNull()
                line("Локальная модель",if(model!=null) "Модель проверена и загружена: "+(model.bytes/1024/1024)+" МБ, GGUF v"+model.ggufVersion+", SHA-256 "+model.sha256.take(16)+"…" else "Ошибка импорта: "+result.exceptionOrNull()?.message)
            }
        }
    }
    private companion object{const val REQUEST_MODEL=4102;const val REQUEST_PROJECT=4104}
    private fun settings(){
        val box=LinearLayout(this).apply{orientation=1;setPadding(20,4,20,0)}
        fun field(h:String,v:String,secret:Boolean=false)=EditText(this).apply{hint=h;setText(v);if(secret)inputType=129}
        val base=field("API base URL",secrets.base);val model=field("ID модели",secrets.model);val token=field("API-ключ",secrets.token,true)
        val owner=field("GitHub owner",secrets.githubOwner);val repo=field("GitHub repository",secrets.githubRepo)
        val ghToken=field("GitHub fine-grained token (Contents: RW, Actions: Read)",secrets.githubToken,true)
        val ghBranch=field("Рабочая GitHub-ветка",secrets.githubBranch)
        box.addView(base);box.addView(model);box.addView(token)
        box.addView(TextView(this).apply{text="Исходный проект и CI";setTextColor(-1);textSize=16f})
        box.addView(owner);box.addView(repo);box.addView(ghToken);box.addView(ghBranch)
        AlertDialog.Builder(this).setTitle("Настройки").setView(ScrollView(this).apply{addView(box)}).setPositiveButton("Сохранить"){_,_->secrets.base=base.text.toString();secrets.model=model.text.toString();secrets.token=token.text.toString();secrets.githubOwner=owner.text.toString();secrets.githubRepo=repo.text.toString();secrets.githubToken=ghToken.text.toString();secrets.githubBranch=ghBranch.text.toString();Toast.makeText(this,"Ключи сохранены в Android Keystore",Toast.LENGTH_SHORT).show()}.setNegativeButton("Отмена",null).show()
    }
    override fun onDestroy(){rokidPanel?.close();downloadLive?.removeObserver(downloadObserver);runCatching{worker.execute{runCatching{runBlocking{localModels.close()}};memory.close()}};worker.shutdown();super.onDestroy()}
}
