package com.daxiaamu.bambumonitor

import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.*
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

private const val account="https://account.xiaomi.com"
private const val cloud="https://api.mijia.tech/app"
private const val ua="BambuMonitorPro/1.0 (Android)"
private fun trusted(url:String):HttpUrl {
    val u=url.toHttpUrl()
    require(u.isHttps && u.port==443 && listOf("xiaomi.com","mi.com","mijia.tech","xiaomi.net").any { u.host==it || u.host.endsWith(".$it") })
    return u
}

class MiLogin {
    private val deviceId=UUID.randomUUID().toString().replace("-","").take(16)
    private val jar=object:CookieJar {
        val cookies=mutableListOf<Cookie>()
        override fun saveFromResponse(url:HttpUrl,cookies:List<Cookie>){
            cookies.forEach { next ->
                this.cookies.removeAll { it.name==next.name && it.domain==next.domain }
                this.cookies.add(next)
            }
        }
        override fun loadForRequest(url:HttpUrl)=cookies.filter{it.matches(url)}
    }
    private val client=http.newBuilder().cookieJar(jar).readTimeout(125,TimeUnit.SECONDS).build()
    private var poll=""
    fun cancel()=client.dispatcher.cancelAll()
    private fun get(url:String):ByteArray {
        var target=trusted(url)
        repeat(5) {
            val req=Request.Builder().url(target).header("User-Agent",ua).build()
            client.newCall(req).execute().use { response ->
                if(response.isRedirect) target=trusted(target.resolve(response.header("Location")!!)!!.toString())
                else {
                    if(!response.isSuccessful) throw DeviceError("小米登录失败 HTTP ${response.code}")
                    return response.body!!.bytes()
                }
            }
        }
        throw DeviceError("登录跳转异常")
    }
    private fun data(url:String)=JSONObject(String(get(url)).removePrefix("&&&START&&&"))
    fun qr():ByteArray {
        jar.cookies+=Cookie.Builder().name("deviceId").value(deviceId).hostOnlyDomain("account.xiaomi.com").secure().build()
        val location=trusted(data("$account/pass/serviceLogin?_json=true&sid=mijia&_locale=zh_CN").getString("location"))
        val url="$account/longPolling/loginUrl".toHttpUrl().newBuilder().encodedQuery(location.encodedQuery)
            .setQueryParameter("theme","").setQueryParameter("bizDeviceType","")
            .setQueryParameter("_hasLogo","false").setQueryParameter("_qrsize","360")
            .setQueryParameter("_dc",System.currentTimeMillis().toString()).build()
        val resp=data(url.toString())
        poll=resp.getString("lp")
        return get(resp.getString("qr"))
    }
    fun finish():String {
        val result=data(poll)
        if(!result.has("location")) throw DeviceError("未完成扫码授权，请重试")
        get(result.getString("location"))
        val token=jar.cookies.lastOrNull { it.name=="serviceToken" }?.value ?: throw DeviceError("未获得米家授权")
        return json("cUserId" to result.getString("cUserId"),"serviceToken" to token,
            "deviceId" to deviceId,"ssecurity" to result.getString("ssecurity")).toString()
    }
}

private fun ByteArray.b64()=Base64.getEncoder().encodeToString(this)
private fun String.bytes64()=Base64.getDecoder().decode(this)
private fun ByteArray.digest(alg:String)=MessageDigest.getInstance(alg).digest(this)

// The Xiaomi wire format uses RC4-drop1024 independently for each parameter, inside HTTPS.
class MiEnvelope(secret:String,nonce:ByteArray) {
    private val key=(secret.bytes64()+nonce).digest("SHA-256")
    fun crypt(input:ByteArray):ByteArray {
        val box=IntArray(256){it}
        var j=0
        fun swap(i:Int) { val tmp=box[i];box[i]=box[j];box[j]=tmp }
        for(i in box.indices){ j=(j+box[i]+key[i%key.size].toInt()) and 255;swap(i) }
        j=0
        val out=ByteArray(input.size)
        for(n in 0 until 1024+input.size){
            val i=(n+1) and 255
            j=(j+box[i]) and 255;swap(i)
            if(n>=1024) out[n-1024]=(input[n-1024].toInt() xor box[(box[i]+box[j]) and 255]).toByte()
        }
        return out
    }
    fun sign(path:String,p:Map<String,String>):String {
        val parts=listOf("POST",path)+p.map { "${it.key}=${it.value}" }+key.b64()
        return parts.joinToString("&").toByteArray().digest("SHA-1").b64()
    }
}
internal fun cloudRequest(d:Device,value:Boolean?,fresh:Boolean):JSONObject =
    json("params" to JSONArray().put(property(d,value))).apply {
        // After a write ask the device, not the cloud cache, for its actual state.
        if(fresh && value==null)put("datasource",2)
    }

class Xiaomi(session:String) {
    private val auth=if(session.isNotBlank()) JSONObject(session) else throw DeviceError("请先扫码连接米家")
    private fun call(path:String,data:JSONObject):Any {
        val secret=auth.getString("ssecurity")
        val nonce=ByteBuffer.allocate(12).putLong(SecureRandom().nextLong()).putInt((System.currentTimeMillis()/60000).toInt()).array()
        val enc=MiEnvelope(secret,nonce)
        val p=linkedMapOf("data" to data.toString())
        p["rc4_hash__"]=enc.sign(path,p)
        p.keys.toList().forEach { p[it]=enc.crypt(p.getValue(it).toByteArray()).b64() }
        p["signature"]=enc.sign(path,p);p["ssecurity"]=secret;p["_nonce"]=nonce.b64()
        val token=auth.getString("serviceToken")
        val cookies="cUserId=${auth.getString("cUserId")}; serviceToken=$token; yetAnotherServiceToken=$token; "+
            "PassportDeviceId=${auth.getString("deviceId")}; timezone_id=Asia/Shanghai; timezone=GMT+08:00; locale=zh_CN; countryCode=CN"
        val body=FormBody.Builder().apply { p.forEach{(k,v)->add(k,v)} }.build()
        val req=Request.Builder().url(cloud+path).post(body).header("User-Agent",ua)
            .header("Cookie",cookies).header("miot-encrypt-algorithm","ENCRYPT-RC4")
            .header("miot-accept-encoding","GZIP").header("x-xiaomi-protocal-flag-cli","PROTOCAL-HTTP2").build()
        val resp=request(req).trim()
        val result=if(resp.startsWith("{")) JSONObject(resp) else {
            val raw=enc.crypt(resp.bytes64())
            val bytes=if(raw.firstOrNull()?.toInt()==31) GZIPInputStream(raw.inputStream()).use { it.readBytes() } else raw
            JSONObject(String(bytes))
        }
        if(result.optInt("code")!=0) throw DeviceError("米家请求失败 ${result.optInt("code")}，请检查授权")
        return result.get("result")
    }
    fun climates(devices:List<Device>):Map<String,Climate> =
        readClimates(devices){params->call("/miotspec/prop/get",params) as JSONArray}

    fun devices():List<Device> {
        val list=mutableListOf<JSONObject>()
        val homes=runCatching {
            call("/v2/homeroom/gethome_merged",json("fg" to true,"fetch_share" to true,"fetch_share_dev" to true,
                "limit" to 300,"app_ver" to 7,"plat_form" to 0)) as JSONObject
        }.getOrNull()
        for(home in homes?.optJSONArray("homelist").objects()) {
            var start=""
            runCatching {
                for(page in 1..30){
                    val part=call("/home/home_device_list",json("home_owner" to home.getLong("uid"),"home_id" to home.getLong("id"),
                        "limit" to 200,"start_did" to start,"get_split_device" to true,"support_smart_home" to true,
                        "get_third_device" to true)) as JSONObject
                    list+=part.optJSONArray("device_info").objects()
                    val next=part.optString("max_did")
                    if(!part.optBoolean("has_more") || next==start || next.isBlank()) break
                    start=next
                }
            }
        }
        if(list.isEmpty()){
            val r=call("/v2/home/device_list_page",json("get_split_device" to true,"support_smart_home" to true,
                "get_third_device" to true,"getVirtualModel" to true)) as JSONObject
            list+=r.optJSONArray("list").objects()
        }
        return list.filter { it.optString("did").isNotEmpty() }.distinctBy { it.getString("did") }.map {
            Device(name=it.optString("name"),id=it.getString("did"),model=it.optString("model"),route=Route.MI)
        }.sortedBy { it.name }
    }
    fun state(d:Device,value:Boolean?,fresh:Boolean=false):Boolean {
        if(d.isMeter)throw DeviceError("温湿度计仅读取数据")
        val path=if(value==null) "/miotspec/prop/get" else "/miotspec/prop/set"
        val result=call(path,cloudRequest(d,value,fresh)) as JSONArray
        return readResult(result,value)
    }
}
