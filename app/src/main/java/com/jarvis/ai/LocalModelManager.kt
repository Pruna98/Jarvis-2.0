package com.jarvis.ai
import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
/** Single owner for model lifecycle and serialized inference. */
internal class LocalModelManager private constructor(context:Context) {
 sealed interface State {
  data object Initializing:State
  data object EngineReady:State
  data class ModelReady(val path:String,val sha256:String):State
  data class Failed(val message:String):State
  data object Closed:State
 }
 private val app=context.applicationContext
 private val lifecycle=Mutex();private val inference=Mutex()
 private val mutable=MutableStateFlow<State>(State.Initializing)
 val state:StateFlow<State> = mutable.asStateFlow()
 private var runtime:LocalModelRuntime?=null
 suspend fun initialize()=lifecycle.withLock {
  if(runtime!=null)return@withLock
  try{runtime=LocalModelRuntime.create(app);mutable.value=State.EngineReady}
  catch(e:Exception){mutable.value=State.Failed(e.message?: "Ошибка инициализации");throw e}
 }
 suspend fun load(model:LocalModelFileStore.ImportedModel)=lifecycle.withLock {
  val engine=runtime?:LocalModelRuntime.create(app).also{runtime=it}
  val fit=DeviceResourcePolicy.assess(app,model.bytes);check(fit.allowed){fit.reason?: "Модель не проходит проверку ресурсов."}
  inference.withLock {
   try{engine.loadModel(model.file.absolutePath);mutable.value=State.ModelReady(model.file.absolutePath,model.sha256)}
   catch(e:Exception){mutable.value=State.Failed(e.message?: "Ошибка загрузки модели");throw e}
  }
 }
 suspend fun generate(prompt:String):String=inference.withLock {
  require(prompt.isNotBlank()){"Пустой запрос."};check(mutable.value is State.ModelReady){"Локальная модель не загружена."}
  try{runtime?.generate(prompt)?:error("Движок не инициализирован")}
  catch(e:CancellationException){throw e}
  catch(e:Exception){mutable.value=State.Failed(e.message?: "Ошибка генерации");throw e}
 }
 suspend fun unload()=lifecycle.withLock { inference.withLock { runtime?.close();runtime=null;mutable.value=State.Closed } }
 suspend fun close()=unload()
 companion object{fun create(context:Context)=LocalModelManager(context)}
}
