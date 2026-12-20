package com.daxiaamu.bambumonitor

import java.io.DataInputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder.LITTLE_ENDIAN
import java.security.MessageDigest
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlinx.coroutines.*
import org.json.JSONObject

// The printer's model history and its external FTPS volume are distinct.
// Read-only media protocol; never construct a history path from a job title.
// https://github.com/ClusterM/open-bamboo-networking/blob/master/research/06.04-port-6000.md
internal fun historyItems(reply:JSONObject)=reply.optJSONArray("file_lists").objects().mapNotNull{entry->
    val path=entry.optString("path")
    val bytes=entry.optLong("size",-1)
    val name=path.substringAfterLast('/')
    if(!Listing.safe(path) || path.substringBeforeLast('/')!="/userdata/model/history" ||
        !name.endsWith(".3mf",true) || name.any{it in "?#%"} || bytes<=0)return@mapNotNull null
    CardItem(path,false,bytes,entry.optString("time")+"|"+entry.optString("date"),internalStorage=true)
}

// Download replies have a JSON prefix, two line breaks and binary data.
// Locate the framing boundary without decoding or trimming the slice bytes.
internal fun mediaHeader(data:ByteArray):Pair<JSONObject,Int>{
    var depth=0
    var quoted=false
    var escaped=false
    for(i in 0 until minOf(data.size,4*1024*1024)){
        val c=data[i].toInt().toChar()
        when{
            escaped -> escaped=false
            quoted && c=='\\' -> escaped=true
            c=='"' -> quoted=!quoted
            quoted -> continue
            c=='{' -> depth++
            c=='}' && --depth==0 -> {
                val end=i+1
                val header=JSONObject(String(data,0,end,Charsets.UTF_8))
                val offset=when{
                    end+2<=data.size && data[end]==10.toByte() && data[end+1]==10.toByte() -> end+2
                    end+4<=data.size && String(data,end,4,Charsets.US_ASCII)=="\r\n\r\n" -> end+4
                    else -> end
                }
                return header to offset
            }
        }
    }
    throw DeviceError("机内存储响应异常")
}

internal class InternalModels private constructor(private val socket:SSLSocket){
    private val input=DataInputStream(socket.inputStream.buffered())
    private val out=socket.outputStream
    private var frame=kotlin.random.Random.nextInt(1,Int.MAX_VALUE/2)
    private var sequence=0
    private fun send(bytes:ByteArray,login:Boolean=false){
        out.write(ByteBuffer.allocate(16).order(LITTLE_ENDIAN).putInt(bytes.size)
            .putInt(if(login)0x0101013f else 0x0102013f).putInt(frame++).array())
        out.write(bytes)
        out.flush()
    }
    private fun receive(login:Boolean=false):ByteArray{
        val head=ByteBuffer.wrap(ByteArray(16).also{input.readFully(it)}).order(LITTLE_ENDIAN)
        val size=head.int
        // Different firmware revisions set different flags in the frame header.
        // Validate the actual reply type and sequence inside the encrypted session.
        val channel=head.int
        require(channel and 0x00ffffff == (if(login)0x0001013f else 0x0002013f))
        require(size in 0..(if(login)256 else 4*1024*1024))
        return ByteArray(size).also{input.readFully(it)}
    }
    private fun setup(printer:Printer){
        val auth=ByteArray(16)
        "bblp".toByteArray().copyInto(auth)
        printer.code.toByteArray().copyInto(auth,8)
        send(auth,true)
        val ack=receive(true)
        if(ack.size!=4 || ack.any{it.toInt()!=0})throw DeviceError("机内存储登录失败")
        send(json("mtype" to 12291,"sequence" to 0,"req" to json("mtype" to 12289,"t_av" to 1,
            "peer_t" to 3,"pid" to "%08x".format(frame),"ver" to "02.03.00.00")).toString().toByteArray())
        val setup=mediaHeader(receive()).first
        require(setup.optInt("mtype")==12291 && setup.optInt("sequence",-1)==0 && setup.optInt("result",-1)==0)
    }
    private suspend fun read(cmd:Int,req:JSONObject,accept:(JSONObject,ByteArray,Int)->Unit){
        require(cmd==1 || cmd==4 || cmd==7)
        send(json("mtype" to 12289,"sequence" to ++sequence,"cmdtype" to cmd,"req" to req).toString().toByteArray())
        repeat(if(cmd==4)32768 else 32){
            currentCoroutineContext().ensureActive()
            val data=receive()
            val (head,offset)=mediaHeader(data)
            if(head.optInt("mtype")!=12289 || head.optInt("sequence",-1)!=sequence || head.optInt("cmdtype",cmd)!=cmd)return@repeat
            val result=head.optInt("result",-1)
            if(result !in 0..1)throw DeviceError(if(cmd==4)"打印机未开放机内切片读取（$result）" else "无法读取机内历史（$result）")
            accept(head.getJSONObject("reply"),data,offset)
            if(result==0)return
        }
        throw DeviceError("机内响应超出范围")
    }
    suspend fun list():List<CardItem>{
        val items=mutableListOf<CardItem>()
        read(7,json("peer" to "studio","api_version" to 2)){info,_,_->
            android.util.Log.d("PanelHistory","internal capability=${info.optBoolean("allow_internal_model_download")}, declared=${info.has("allow_internal_model_download")}")
            if(!info.optBoolean("allow_internal_model_download",false))
                throw DeviceError("未在外部存储找到原文件，打印机未声明支持机内切片下载")
        }
        read(1,json("type" to "model","storage" to "internal","api_version" to 2,"notify" to "DETAIL")){reply,_,_->
            items+=historyItems(reply)
            require(items.size<=2048)
        }
        return items
    }
    suspend fun download(item:CardItem,file:File,progress:(Long)->Unit):List<Plate>{
        require(item.internalStorage && item.size>0)
        if(item.size>minOf(512L*1024*1024,file.parentFile!!.usableSpace/2))throw DeviceError("切片过大或手机空间不足")
        val digest=MessageDigest.getInstance("MD5")
        var length=0L
        file.outputStream().buffered().use{stream->
            read(4,json("path" to item.path,"offset" to 0)){reply,data,offset->
                val count=data.size-offset
                length+=count
                require(length<=item.size)
                progress(length)
                stream.write(data,offset,count)
                digest.update(data,offset,count)
                val expected=reply.optString("file_md5")
                if(expected.isNotEmpty())require(length==item.size && digest.digest().hexDigest().equals(expected,true))
            }
        }
        if(length!=item.size)throw DeviceError("机内切片大小已变化")
        android.util.Log.d("PanelHistory","Slice received")
        return Slices.read(file)
    }
    companion object {
        suspend fun <T> use(printer:Printer,tls:SSLSocketFactory,block:suspend InternalModels.()->T):T=withContext(Dispatchers.IO){
            try{
                (tls.createSocket() as SSLSocket).use{socket->
                    socket.soTimeout=8000
                    socket.connect(InetSocketAddress(printer.ip,6000),5000)
                    socket.startHandshake()
                    val media=InternalModels(socket)
                    media.setup(printer)
                    media.block()
                }
            }catch(e:CancellationException){throw e}
            catch(e:DeviceError){throw e}
            catch(e:Exception){
                android.util.Log.w("PanelHistory","Read failed: ${e.javaClass.simpleName} at ${e.stackTrace.firstOrNull()}")
                throw DeviceError("无法读取机内历史，请检查原文件是否在外部存储")
            }
        }
    }
}
