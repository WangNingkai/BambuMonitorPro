package com.daxiaamu.bambumonitor

import java.io.*
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.*
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.*

internal data class CardItem(val path:String,val folder:Boolean,val size:Long,val stamp:String="",val internalStorage:Boolean=false){
    val name=path.substringAfterLast('/')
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
    // Keep the decoder alive across FTPS reads. A packet can split a CRLF or
    // any byte of a Chinese file name. Only complete lines reach this parser.
    private class Parser(private val dir:String){
        init { require(safe(dir)) }
        val rows=ArrayList<CardItem>()
        private val seen=HashSet<String>()
        private var valid=false
        private var unrecognised=false
        fun accept(line:String){
            if(line.isBlank() || line.trimStart().startsWith("total "))return
            unrecognised=true
            if(line.length>4096)return
            val a=unix.matchEntire(line)?.groupValues
            val b=if(a==null)dos.matchEntire(line)?.groupValues else null
            val c=if(a==null && b==null)mlsd.matchEntire(line)?.groupValues else null
            val folder:Boolean
            val name:String
            val bytes:Long
            val stamp:String
            when {
                a!=null->{folder=a[1]=="d";name=a[4];bytes=a[2].toLongOrNull()?:-1;stamp=a[3]}
                b!=null->{folder=b[2]=="<DIR>";name=b[3];bytes=b[2].toLongOrNull()?:0;stamp=b[1]}
                c!=null->{
                    val facts=c[1].split(';').associate{it.substringBefore('=').lowercase() to it.substringAfter('=')}
                    if(facts["type"] !in listOf("dir","file"))return
                    folder=facts["type"]=="dir";name=c[2];bytes=facts["size"]?.toLongOrNull()?:-1;stamp=facts["modify"].orEmpty()
                }
                else->return
            }
            valid=true
            if('/' in name || name.startsWith('.') || '\uFFFD' in name)return
            val path=dir.trimEnd('/')+"/"+name
            val item=CardItem(path,folder,bytes,stamp)
            if((folder || item.printable) && safe(path) && seen.add(path))rows.add(item)
        }
        fun finish():List<CardItem>{
            if(!valid && unrecognised)throw DeviceError("无法识别存储卡目录格式")
            return rows
        }
    }

    suspend fun read(dir:String,input:InputStream,onPartial:(suspend (List<CardItem>)->Unit)?=null):List<CardItem>{
        val parser=Parser(dir)
        val reader=input.bufferedReader(Charsets.UTF_8)
        var published=0
        var last=0L
        while(true){
            coroutineContext.ensureActive()
            val line=reader.readLine()?:break
            parser.accept(line)
            if(onPartial!=null && parser.rows.size>published){
                val time=System.nanoTime()
                if(published==0 || parser.rows.size==8 || time-last>=100_000_000L){
                    onPartial(parser.rows.toList())
                    published=parser.rows.size
                    last=time
                }
            }
        }
        val rows=parser.finish()
        if(onPartial!=null && published<rows.size)onPartial(rows.toList())
        return rows
    }

    fun parse(dir:String,data:String):List<CardItem>{
        val parser=Parser(dir)
        data.lineSequence().forEach(parser::accept)
        return parser.finish().sortedWith(compareBy<CardItem>{if(it.name.equals("cache",true)&&it.folder)0 else if(it.folder)2 else 1}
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

// Enforce the byte limit before decoding names or writing a partial download.
internal class CardInput(private val source:InputStream,private val limit:Long):InputStream(){
    var count=0L
        private set
    private fun track(n:Int){
        if(n>0)count+=n
        if(count>limit)throw DeviceError("文件或目录过大")
    }
    override fun read():Int=source.read().also{if(it>=0)track(1)}
    override fun read(bytes:ByteArray,offset:Int,length:Int):Int=
        source.read(bytes,offset,length).also(::track)
}

// Android Conscrypt indexes sessions by the underlying socket's getPort(),
// even when createSocket(..., host, 990, ...) specifies the logical peer.
// Both channels belong to one pinned FTPS endpoint. The TCP connection
// still goes to the PASV port on the paired IP, never the server-supplied IP.
internal open class FtpsSocket:Socket(){
    override fun getPort():Int=if(isConnected)990 else super.getPort()
}

// Implicit FTPS. Only LIST and RETR are supported.
internal class SdCard(private val printer:Printer,private val factory:SSLSocketFactory,
    private val newSocket:()->Socket={FtpsSocket()}){
    private fun Socket.tcp(port:Int)=apply{
        try{soTimeout=15000;connect(InetSocketAddress(printer.ip,port),6500)}
        catch(e:Exception){close();throw e}
    }
    private fun secure(s:Socket)=(factory.createSocket(s,printer.ip,990,true) as SSLSocket).apply{
        soTimeout=15000
        if("TLSv1.2" in supportedProtocols)enabledProtocols=arrayOf("TLSv1.2")
        if(android.os.Build.VERSION.SDK_INT>=29 && android.net.ssl.SSLSockets.isSupportedSocket(this))
            android.net.ssl.SSLSockets.setUseSessionTickets(this,true)
    }
    private suspend fun transfer(path:String,dir:Boolean,limit:Long,consume:suspend(CardInput)->Unit)=coroutineScope{
        require(printer.ready && Listing.safe(path))
        // When a row is opened mid-LIST, close both underlying sockets promptly
        // instead of waiting for a blocking handshake or read timeout.
        val base=newSocket()
        val raw=newSocket()
        try{
            async { exchange(base,raw,path,dir,limit,consume) }.await()
        }finally{
            runCatching{raw.close()}
            runCatching{base.close()}
        }
    }
    private suspend fun exchange(base:Socket,raw:Socket,path:String,dir:Boolean,limit:Long,consume:suspend(CardInput)->Unit){
        var stage="连接存储卡"
        try{
            secure(base.tcp(990)).use{control->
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
                        522->"打印机未接受加密数据连接（FTPS 522）"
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
                raw.tcp(port).use{
                    command((if(dir)"LIST " else "RETR ")+path,125,150)
                    secure(raw).use{data->
                        data.startHandshake()
                        consume(CardInput(data.inputStream,limit))
                    }
                }
                reply(226,250)
            }
        }catch(e:SSLException){throw DeviceError("$stage 的加密连接失败，请核对设备证书和 FTPS 支持")}
        catch(e:java.net.SocketTimeoutException){throw DeviceError("$stage 超时，请重试")}
        catch(e:IOException){throw DeviceError("$stage 失败，请检查网络、存储卡和局域网访问权限")}
    }
    suspend fun list(dir:String,onPartial:(suspend (List<CardItem>)->Unit)?=null):List<CardItem> = withContext(Dispatchers.IO){
        var rows=emptyList<CardItem>()
        transfer(dir,true,4L*1024*1024){rows=Listing.read(dir,it,onPartial)}
        // Only commit this result after the server's final 226/250 reply.
        rows
    }
    // The caller owns the temporary file until the selected plate changes or the view closes.
    suspend fun download(item:CardItem,file:File,progress:(Long)->Unit):List<Plate> = withContext(Dispatchers.IO){
        require(item.printable && Listing.safe(item.path))
        val limit=minOf(if(item.raw)PREVIEW_BYTES else 512L*1024*1024,file.parentFile!!.usableSpace/2)
        if(item.size>limit || item.size<=0)throw DeviceError("文件过大、为空或手机空间不足")
        file.outputStream().buffered().use{out->
            transfer(item.path,false,item.size){stream->
                val buf=ByteArray(65536)
                while(true){
                    coroutineContext.ensureActive()
                    val n=stream.read(buf)
                    if(n<0)break
                    out.write(buf,0,n)
                    progress(stream.count)
                }
            }
        }
        if(file.length()!=item.size)throw DeviceError("文件大小已变化，请刷新列表")
        ensureActive()
        if(item.raw)listOf(Plate(0)) else Slices.read(file)
    }
}
private val spaces=Regex("\\s+")
private val numericDate=Regex("""\d{14}(\.\d+)?""")
private val mlsdFormat=java.time.format.DateTimeFormatter.ofPattern("uuuuMMddHHmmss")
private val dosFormat=java.time.format.DateTimeFormatter.ofPattern("MM-dd-yy hh:mma",java.util.Locale.US)
private val months=listOf("jan","feb","mar","apr","may","jun","jul","aug","sep","oct","nov","dec")
internal fun CardItem.fileDate(today:java.time.LocalDate):java.time.LocalDateTime?=runCatching{
    if(stamp.isBlank())return@runCatching null
    val fields=stamp.trim().split(spaces)
    when {
        numericDate.matches(stamp)->java.time.LocalDateTime.parse(stamp.take(14),mlsdFormat)
        fields.size==3->{
            val month=months.indexOf(fields[0].lowercase())+1
            val day=fields[1].toInt()
            val time=fields[2]
            if(':' in time){
                val year=if(month*100+day>today.monthValue*100+today.dayOfMonth)today.year-1 else today.year
                java.time.LocalDateTime.of(year,month,day,time.substringBefore(':').toInt(),time.substringAfter(':').toInt())
            }else java.time.LocalDate.of(time.toInt(),month,day).atStartOfDay()
        }
        else->java.time.LocalDateTime.parse(stamp,dosFormat)
    }
}.getOrNull()

internal fun cardRows(files:List<CardItem>,query:String,recent:Boolean,today:java.time.LocalDate=java.time.LocalDate.now()):List<CardItem>{
    val term=query.trim()
    val matches=if(term.isEmpty())files else files.filter{it.name.contains(term,true)}
    return DirectorySnapshot.complete(matches,today).rows(recent)
}
