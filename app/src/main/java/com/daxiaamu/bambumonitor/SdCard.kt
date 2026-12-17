package com.daxiaamu.bambumonitor

import java.io.*
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.*
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.*

internal data class CardItem(val path:String,val folder:Boolean,val size:Long,val stamp:String=""){
    val name get()=path.substringAfterLast('/')
    val raw get()=name.endsWith(".gcode",true)
    val printable get()=!folder && (raw || name.endsWith(".3mf",true))
    val parent get()=path.substringBeforeLast('/').ifEmpty{"/"}
}

internal object Listing {
    fun safe(path:String)=path.startsWith('/') && path.length<=768 && path.none{it.isISOControl() || it=='\\'} &&
        (path=="/" || path.drop(1).split('/').all{ it.isNotBlank() && it!="." && it!=".." && it==it.trim() })
    private val unix=Regex("""^([d-])\S+\s+\d+\s+\S+\s+\S+\s+(\d+)\s+(\S+\s+\d+\s+\S+)\s+(.+)$""")
    private val dos=Regex("""^(\d\d-\d\d-\d+\s+\S+)\s+(<DIR>|\d+)\s+(.+)$""")
    private val mlsd=Regex("""^((?:\w+=[^;]*;)+) (.+)$""")
    fun parse(dir:String,data:String):List<CardItem>{
        require(safe(dir))
        var valid=0
        val rows=data.lineSequence().mapNotNull{line->
            val a=unix.matchEntire(line)?.groupValues
            val b=dos.matchEntire(line)?.groupValues
            val c=mlsd.matchEntire(line)?.groupValues
            val folder:Boolean
            val name:String
            val bytes:Long
            val stamp:String
            when {
                a!=null->{folder=a[1]=="d";name=a[4];bytes=a[2].toLongOrNull()?:-1;stamp=a[3]}
                b!=null->{folder=b[2]=="<DIR>";name=b[3];bytes=b[2].toLongOrNull()?:0;stamp=b[1]}
                c!=null->{
                    val facts=c[1].split(';').associate{it.substringBefore('=').lowercase() to it.substringAfter('=')}
                    if(facts["type"] !in listOf("dir","file"))return@mapNotNull null
                    folder=facts["type"]=="dir";name=c[2];bytes=facts["size"]?.toLongOrNull()?:-1;stamp=facts["modify"].orEmpty()
                }
                else->return@mapNotNull null
            }
            valid++
            val path=dir.trimEnd('/')+"/"+name
            if('/' in name || name.startsWith('.') || '\uFFFD' in name || !safe(path))return@mapNotNull null
            CardItem(path,folder,bytes,stamp).takeIf{folder || it.printable}
        }.distinctBy{it.path}.toList()
        if(valid==0 && data.isNotBlank() && !data.trim().startsWith("total "))throw DeviceError("无法识别存储卡目录格式")
        return rows.sortedWith(compareBy<CardItem>{if(it.name.equals("cache",true)&&it.folder)0 else if(it.folder)2 else 1}
            .thenBy{it.name.lowercase()})
    }
    fun passive(reply:String):Int{
        val pair=Regex("""\((?:\d{1,3},){4}(\d{1,3}),(\d{1,3})\)""").find(reply.replace(" ",""))?.groupValues
            ?:throw DeviceError("未取得存储卡数据端口")
        val a=pair[1].toInt();val b=pair[2].toInt()
        require(a in 4..255 && b in 0..255)
        return a*256+b
    }
}

// Implicit FTPS. Only LIST and RETR are supported, and the passive socket always
// connects back to the paired printer. Reuse the control channel TLS session cache.
internal class SdCard(private val printer:Printer,private val factory:SSLSocketFactory){
    private fun tcp(port:Int)=Socket().apply{
        try{soTimeout=15000;connect(InetSocketAddress(printer.ip,port),6500)}
        catch(e:Exception){close();throw e}
    }
    private fun secure(s:Socket)=(factory.createSocket(s,printer.ip,990,true) as SSLSocket).apply{
        soTimeout=15000
        if("TLSv1.2" in supportedProtocols)enabledProtocols=arrayOf("TLSv1.2")
    }
    private suspend fun transfer(path:String,dir:Boolean,out:OutputStream,limit:Long,progress:(Long)->Unit){
        require(printer.ready && Listing.safe(path))
        var stage="连接存储卡"
        try{
            tcp(990).use{base->secure(base).use{control->
                control.startHandshake()
                val input=control.inputStream.bufferedReader()
                val output=control.outputStream.bufferedWriter()
                fun reply(vararg codes:Int):String{
                    val first=input.readLine()?:throw EOFException()
                    val code=first.take(3).toIntOrNull()?:throw IOException()
                    if(first.getOrNull(3)=='-'){
                        var count=0
                        while(++count<=50 && !(input.readLine()?:throw EOFException()).startsWith("$code ")){}
                        if(count>50)throw IOException()
                    }
                    if(code !in codes)throw DeviceError(when(code){
                        530->"存储卡认证失败，请检查访问码及局域网权限"
                        550->"无法读取目录或文件，请刷新并确认已插卡"
                        else->"$stage 失败（FTPS $code）"
                    })
                    return first
                }
                fun command(line:String,vararg codes:Int):String{
                    require(line.none{it=='\r'||it=='\n'})
                    output.write(line+"\r\n");output.flush()
                    return reply(*codes)
                }
                reply(220)
                stage="存储卡登录"
                if(command("USER bblp",230,331).startsWith("331"))command("PASS "+printer.code,230)
                command("PBSZ 0",200);command("PROT P",200);command("TYPE I",200)
                stage=if(dir)"读取目录" else "读取切片"
                val port=Listing.passive(command("PASV",227))
                tcp(port).use{raw->
                    command((if(dir)"LIST " else "RETR ")+path,125,150)
                    secure(raw).use{data->
                        data.startHandshake()
                        val buf=ByteArray(65536)
                        var total=0L
                        val stream=data.inputStream
                        while(true){
                            coroutineContext.ensureActive()
                            val n=stream.read(buf)
                            if(n<0)break
                            total+=n
                            if(total>limit)throw DeviceError("文件或目录过大")
                            out.write(buf,0,n)
                            progress(total)
                        }
                    }
                }
                reply(226,250)
            }}
        }catch(e:SSLException){throw DeviceError("$stage 的加密连接失败，请核对设备证书和 FTPS 支持")}
        catch(e:java.net.SocketTimeoutException){throw DeviceError("$stage 超时，请重试")}
        catch(e:IOException){throw DeviceError("$stage 失败，请检查网络、存储卡和局域网访问权限")}
    }
    suspend fun list(dir:String):List<CardItem> = withContext(Dispatchers.IO){
        val data=ByteArrayOutputStream()
        transfer(dir,true,data,4L*1024*1024){}
        Listing.parse(dir,data.toString("UTF-8"))
    }
    suspend fun inspect(item:CardItem,cache:File,progress:(Long)->Unit):List<Plate> = withContext(Dispatchers.IO){
        require(item.printable && Listing.safe(item.path))
        if(item.raw)return@withContext listOf(Plate(0))
        val limit=minOf(512L*1024*1024,cache.usableSpace/2)
        if(item.size>limit || item.size<=0)throw DeviceError("文件过大、为空或手机空间不足")
        val file=File.createTempFile("slice-",".tmp",cache)
        try{
            file.outputStream().buffered().use{transfer(item.path,false,it,item.size,progress)}
            if(file.length()!=item.size)throw DeviceError("文件大小已变化，请刷新列表")
            ensureActive()
            Slices.read(file)
        }finally{file.delete()}
    }
}
internal fun CardItem.fileDate(today:java.time.LocalDate):java.time.LocalDateTime?=runCatching{
    val fields=stamp.trim().split(Regex("\\s+"))
    when {
        stamp.matches(Regex("""\d{14}(\.\d+)?"""))->java.time.LocalDateTime.parse(stamp.take(14),
            java.time.format.DateTimeFormatter.ofPattern("uuuuMMddHHmmss"))
        fields.size==3->{
            val month=listOf("jan","feb","mar","apr","may","jun","jul","aug","sep","oct","nov","dec").indexOf(fields[0].lowercase())+1
            val day=fields[1].toInt()
            val time=fields[2]
            if(':' in time){
                val year=if(month*100+day>today.monthValue*100+today.dayOfMonth)today.year-1 else today.year
                java.time.LocalDateTime.of(year,month,day,time.substringBefore(':').toInt(),time.substringAfter(':').toInt())
            }else java.time.LocalDate.of(time.toInt(),month,day).atStartOfDay()
        }
        else->java.time.LocalDateTime.parse(stamp,java.time.format.DateTimeFormatter.ofPattern("MM-dd-yy hh:mma",java.util.Locale.US))
    }
}.getOrNull()

internal fun cardRows(files:List<CardItem>,query:String,recent:Boolean,today:java.time.LocalDate=java.time.LocalDate.now()):List<CardItem>{
    val dates=if(recent)files.associate{it.path to it.fileDate(today)}else emptyMap()
    return files.filter{it.name.contains(query.trim(),true)}
        .sortedWith(compareBy<CardItem>{when{it.folder && it.name.equals("cache",true)->0;it.folder->1;else->2}}
            .thenByDescending{dates[it.path]}.thenBy{it.name.lowercase()})
}
