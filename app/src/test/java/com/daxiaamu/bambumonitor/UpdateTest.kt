package com.daxiaamu.bambumonitor

import java.time.Instant
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

internal fun exampleUpdate(code:Int=BuildConfig.VERSION_CODE+1,body:ByteArray="apk".toByteArray()):String {
    val name="1.5.0"
    val official="https://github.com/$REPO/releases/download/v$name/BambuMonitorPro-$name.apk"
    val urls=(1..5).map{"https://mirror$it.example/$official"}+official
    return json("channel" to "stable","schemaVersion" to 1,"versionCode" to code,"versionName" to name,
        "policyRevision" to code*1000,"maxForcedVersionCode" to 0,"sha256" to body.sha256(),
        "size" to body.size,"urls" to JSONArray(urls),"publishedAt" to "2026-08-12T08:00:00Z",
        "changelog" to "## 更新内容\n- 新增 **后台检查**\n- 支持离人息屏\n".repeat(10)).toString()
}

class UpdateTest {
    @Test fun policy(){
        val raw=exampleUpdate()
        val info=parseRelease(raw,"stable")
        assertTrue(info.code>BuildConfig.VERSION_CODE && !info.forced(BuildConfig.VERSION_CODE))
        assertTrue(UpdateState(info).unread)
        assertFalse(UpdateState(info,read=info.code).unread)
        assertTrue(info.copy(boundary=BuildConfig.VERSION_CODE).forced(BuildConfig.VERSION_CODE))
        assertTrue(UpdateState(info.copy(code=info.code+1),read=info.code).unread)
        assertThrows(Exception::class.java){parseRelease(raw,"beta")}
        for((key,value) in listOf("channel" to "test","maxForcedVersionCode" to info.code,
            "versionCode" to "29","policyRevision" to -1,"sha256" to "123","size" to APK_LIMIT+1,
            "urls" to JSONArray(info.urls.take(5)), "urls" to JSONArray(info.urls.map{it.replace("mirror2","mirror1")}),
            "urls" to JSONArray(info.urls.map{it.replace("https:","http:")}))){
            assertThrows(Exception::class.java){parseRelease(org.json.JSONObject(raw).put(key,value).toString(),"stable")}
        }
    }
    @Test fun preserveManifestBytesAcrossRestarts(){
        val raw=exampleUpdate()+"\n"
        assertEquals(raw,decodeManifest(raw+"    "))
        assertEquals(raw,decodeManifest(raw))
        for(text in listOf(raw,raw+"    ",raw.trimEnd(),raw+"\n")){
            val stored=encodeManifest(text)
            assertFalse(stored.endsWith("\n"))
            assertEquals(text,decodeManifest(stored))
        }
    }
    @Test fun stableMirrorFallback(){
        val pointer=Pointer(42,"a".repeat(64))
        val mirror="cdn.statically.io"
        for(path in listOf("updates/stable.json",pointer.path)){
            assertEquals("https://cdn.statically.io/gh/daxiaamu/BambuMonitorPro@main/$path",
                updateSource(mirror,path))
        }
        assertFalse(updateHttp.followSslRedirects)
        assertEquals(pointer,choosePointer(mapOf("cdn.jsdelivr.net" to pointer,mirror to pointer),null))
    }
    @Test fun pointerQuorum(){
        val a=Pointer(42,"a".repeat(64))
        val b=a.copy(sha="b".repeat(64))
        val old=a.copy(revision=41)
        val api="api.github.com"
        val raw="raw.githubusercontent.com"
        val cdn="cdn.jsdelivr.net"
        assertEquals(a,choosePointer(mapOf(api to a,cdn to old),old))
        assertEquals(a,choosePointer(mapOf(raw to a,cdn to a),null))
        for(votes in listOf(mapOf(api to old),mapOf(api to b),mapOf(api to a,cdn to b),mapOf(raw to a),
            mapOf(cdn to a,"fastly.jsdelivr.net" to a),mapOf(raw to old,cdn to a))){
            assertThrows(Exception::class.java){choosePointer(votes,a)}
        }
        val payload=json("schemaVersion" to 1,"channel" to "stable","policyRevision" to 42,"sha256" to a.sha,
            "manifest" to a.path,"expiresAt" to "2027-01-01T00:00:00Z").toString()
        assertEquals(a,parsePointer(payload,"stable",Instant.EPOCH))
        assertThrows(Exception::class.java){parsePointer(payload,"stable",Instant.parse("2027-01-01T00:00:00Z"))}
        assertTrue(BuildConfig.UPDATE_HOSTS.split(',').distinct().size>=5)
    }
    @Test fun apkIntegrity()=runBlocking {
        val dir=Files.createTempDirectory("panel-feed").toFile()
        val info=parseRelease(exampleUpdate(),"stable")
        val bytes="apk".toByteArray()
        val attempts=mutableListOf<String>()
        var checks=0
        suspend fun fetch()=verifiedFile(dir,info,{checks++},{}) { url,write ->
            attempts+=url
            if(url==info.urls[0])error("offline")
            write((if(url==info.urls[1])"bad".toByteArray() else bytes).inputStream())
        }
        try{
            val target=fetch()
            assertEquals(3,attempts.size)
            assertArrayEquals(bytes,target.readBytes())
            fetch()
            assertEquals(3,attempts.size)
            target.writeText("old")
            fetch()
            assertEquals(6,attempts.size)
            assertEquals(3,checks)
            assertArrayEquals(bytes,target.readBytes())
            assertFalse(dir.listFiles()!!.any{it.extension=="download"})
        }finally{dir.deleteRecursively()}
    }
    @Test fun apkIdentity(){
        val old=ApkIdentity("panel",28,setOf("abc"))
        val next=old.copy(code=29)
        assertTrue(matchesApp(old,next,29))
        for(item in listOf(next.copy(id="other"),next.copy(code=30),next.copy(certificates=setOf("x")),old)){
            assertFalse(matchesApp(old,item,29))
        }
        assertFalse(matchesApp(old,old,28))
    }
    @Test fun timestamps(){
        assertNull(localPublication("not a date"))
        assertNull(localPublication("2026-08-12T08:00:00"))
        assertEquals(localPublication("2026-08-12T08:00:00Z"),localPublication("2026-08-12T16:00:00+08:00"))
        assertNotNull(localPublication("2026-08-12T08:00:00Z"))
    }
}
