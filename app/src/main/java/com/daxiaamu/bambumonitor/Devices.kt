package com.daxiaamu.bambumonitor

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.*
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class DeviceError(val detail:String):Exception(detail)
fun Throwable.explain()=when(this) {
    is DeviceError -> detail
    is java.net.SocketTimeoutException -> "响应超时，请重试"
    is java.io.IOException -> "连接失败，请检查网络和地址"
    else -> "返回数据异常，请检查配置"
}
val http=OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
    .connectTimeout(6,TimeUnit.SECONDS).readTimeout(9,TimeUnit.SECONDS).retryOnConnectionFailure(false).build()

fun request(req:Request,client:OkHttpClient=http):String = client.newCall(req).execute().use {
    if(!it.isSuccessful) throw DeviceError(if(it.code==401) "授权失效，请重新连接" else "请求失败 HTTP ${it.code}")
    it.body!!.string()
}
object Home {
    fun valid(url:String)=runCatching {
        val u=url.toHttpUrl()
        (u.isHttps || privateIp(u.host)) && u.username.isEmpty() && u.password.isEmpty() && u.query==null && u.fragment==null
    }.getOrDefault(false)
    private fun api(c:Config,path:String,body:JSONObject?=null):String {
        if(!valid(c.haUrl) || c.haToken.isBlank()) throw DeviceError("请先连接 Home Assistant")
        val req=Request.Builder().url(c.haUrl.trimEnd('/')+"/api/"+path).header("Authorization","Bearer "+c.haToken)
        if(body!=null) req.post(body.toString().toRequestBody("application/json".toMediaType()))
        return request(req.build())
    }
    fun devices(c:Config)=JSONArray(api(c,"states")).objects().mapNotNull {
        val id=it.getString("entity_id")
        if(id.substringBefore('.') !in listOf("light","switch","fan","input_boolean")) null
        else Device(name=it.optJSONObject("attributes")?.optString("friendly_name",id)?:id,route=Route.HA,id=id,model=id)
    }.sortedBy { it.name }
    fun state(c:Config,d:Device,value:Boolean?):Boolean {
        if(value!=null) {
            val service=if(value) "turn_on" else "turn_off"
            api(c,"services/"+d.id.substringBefore('.')+"/"+service,json("entity_id" to d.id))
            Thread.sleep(500)
        }
        return when(JSONObject(api(c,"states/"+d.id)).optString("state")){
            "on" -> true; "off" -> false; else -> throw DeviceError("实体不可用")
        }
    }
}

fun property(d:Device,value:Boolean?)=json("did" to if(d.route==Route.MI) d.id else "${d.si}-${d.pi}",
    "siid" to d.si,"piid" to d.pi,"value" to value)

fun readResult(arr:JSONArray,value:Boolean?):Boolean {
    val r=arr.getJSONObject(0)
    if(r.optInt("code",-1) !in (if(value==null) 0..0 else 0..1)) throw DeviceError("属性错误 ${r.optInt("code",-1)}，请检查 SIID / PIID")
    return value ?: when(r.opt("value")?.toString()){
        "true","1","on" -> true; "false","0","off" -> false
        else -> throw DeviceError("不是可读开关")
    }
}

class MiLan(token:String) {
    private val secret=token.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun md5(data:ByteArray)=MessageDigest.getInstance("MD5").digest(data)
    private val key=md5(secret)
    private val iv=md5(key+secret)
    private fun crypt(mode:Int,data:ByteArray)=Cipher.getInstance("AES/CBC/PKCS5Padding").run {
        init(mode,SecretKeySpec(key,"AES"),IvParameterSpec(this@MiLan.iv));doFinal(data)
    }
    fun pack(header:ByteArray,data:JSONObject):ByteArray {
        val body=crypt(Cipher.ENCRYPT_MODE,data.toString().toByteArray())
        val prefix=ByteBuffer.allocate(16).putShort(0x2131).putShort((32+body.size).toShort()).putInt(0)
            .put(header,8,8).array()
        return prefix+md5(prefix+secret+body)+body
    }
    fun unpack(packet:ByteArray,id:Int):JSONObject {
        val body=packet.copyOfRange(32,packet.size)
        check(MessageDigest.isEqual(packet.copyOfRange(16,32),md5(packet.copyOf(16)+secret+body)))
        val json=JSONObject(String(crypt(Cipher.DECRYPT_MODE,body)).trimEnd('\u0000'))
        check(json.getInt("id")==id)
        if(json.has("error")) throw DeviceError("设备不支持该 MIoT 属性")
        return json
    }
    fun state(d:Device,value:Boolean?)=DatagramSocket().use { sock ->
        require(privateIp(d.id))
        sock.connect(InetAddress.getByName(d.id),54321)
        sock.soTimeout=2300
        fun exchange(bytes:ByteArray):ByteArray {
            sock.send(DatagramPacket(bytes,bytes.size))
            val packet=DatagramPacket(ByteArray(8192),8192)
            sock.receive(packet)
            val buf=ByteBuffer.wrap(packet.data)
            check(packet.length>=32 && buf.short.toInt()==0x2131 && buf.short.toInt()==packet.length)
            return packet.data.copyOf(packet.length)
        }
        val header=exchange(byteArrayOf(0x21,0x31,0,32)+ByteArray(28){-1})
        val id=ids.incrementAndGet()
        val payload=json("id" to id,"method" to if(value==null) "get_properties" else "set_properties",
            "params" to JSONArray().put(property(d,value)))
        readResult(unpack(exchange(pack(header,payload)),id).getJSONArray("result"),value)
    }
    companion object { private val ids=AtomicInteger((System.currentTimeMillis()%5000).toInt()) }
}
fun operate(c:Config,d:Device,value:Boolean?=null):Boolean=when(d.route){
    Route.HA -> Home.state(c,d,value)
    Route.LAN -> MiLan(d.token).state(d,value)
    Route.MI -> Xiaomi(c.mi).state(d,value)
}
