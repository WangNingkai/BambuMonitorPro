package com.daxiaamu.bambumonitor

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import kotlinx.coroutines.*
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

data class FoundPrinter(val ip:String,val sn:String,val label:String,val model:String="") {
    internal val kind get()=PrinterKind.advertised(model,sn)
    val compatible get() = privateIp(ip) && (sn.isBlank() || sn.matches(Regex("[A-Za-z0-9]{8,24}")))
    val modelName get() = kind?.title ?: when {
        model.equals("N11",true) -> "P3C"
        model.equals("N10",true) -> "H3C"
        model.isBlank() -> Rack.forSerial(sn)?.model ?: "其他机型"
        model=="C11" -> "P1P"
        model=="N7" -> "P2S"
        else -> model.ifBlank { "其他机型" }
    }
}
fun Context.wifiAddress():String? {
    val cm=getSystemService(ConnectivityManager::class.java)
    return cm.allNetworks.firstNotNullOfOrNull{n->
        if(cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)!=true) null
        else cm.getLinkProperties(n)?.linkAddresses?.firstOrNull{it.address is Inet4Address}?.address?.hostAddress
    }
}

data class DiscoveryReport(val listening:Boolean,val joined:Boolean,val received:Int,val bambu:Int)
object PrinterDiscovery {
    private const val TYPE="urn:bambulab-com:device:3dprinter:1"
    private val serial=Regex("(?i)^([a-z0-9]{15})(?:\\.bambulab\\.(?:com|cn))?$")
    fun parseSubject(dn:String):String? {
        val name=Regex("""(?:^|,)\s*CN=([^,]+)""",RegexOption.IGNORE_CASE).find(dn)?.groupValues?.get(1)?.trim() ?: return null
        return serial.matchEntire(name)?.groupValues?.get(1)?.uppercase()
    }
    fun announcement(address:String,message:String):FoundPrinter? {
        if(!privateIp(address))return null
        val payload=message.trim { it.isWhitespace() || it=='\u0000' }
        val reply=payload.startsWith("HTTP/1.1 200 ",true)
        if(!reply && !payload.startsWith("NOTIFY ",true))return null
        val headers=payload.lineSequence().drop(1).filter { ':' in it }.associate {
            it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim()
        }
        if(reply){
            if(!headers["st"].equals(TYPE,true))return null
        }else {
            if(!headers["nt"].equals(TYPE,true))return null
            // Observed C12 NOTIFY packets omit NTS. Never treat byebye as a live printer.
            if("nts" in headers && !headers["nts"].equals("ssdp:alive",true))return null
        }
        val location=headers["location"]?.removePrefix("http://")?.removePrefix("https://")
            ?.substringBefore('/')?.substringBefore(':')
        if(location!=null && location!=address)return null
        val model=headers["devmodel.bambu.com"].orEmpty().uppercase().filter { it.isLetterOrDigit() || it=='-' }.take(24)
        val id=headers["usn"].orEmpty().removePrefix("uuid:").substringBefore("::")
        val sn=serial.matchEntire(id)?.groupValues?.get(1)?.uppercase().orEmpty()
        if(!reply && "nts" !in headers && (location!=address || model.isBlank() || id.isBlank()))return null
        if(sn.isBlank() && model.isBlank())return null
        val name=headers["devname.bambu.com"].orEmpty().filter{it.isLetterOrDigit() || it in " -_."}.take(32)
        return FoundPrinter(address,sn,name.ifBlank { "Bambu Lab" },model)
    }

    // Metadata only. Abort the TLS handshake after reading the certificate, never send credentials
    // and never change the pins used for the authenticated MQTT or camera connections.
    suspend fun at(ip:String):String=withContext(Dispatchers.IO){
        require(privateIp(ip))
        var candidate:String?=null
        val reader=object:X509TrustManager {
            override fun getAcceptedIssuers()=emptyArray<X509Certificate>()
            override fun checkClientTrusted(c:Array<X509Certificate>,auth:String):Unit=throw CertificateException()
            override fun checkServerTrusted(c:Array<X509Certificate>,auth:String){
                candidate=parseSubject(c.first().subjectX500Principal.name)
                throw CertificateException("metadata only")
            }
        }
        val factory=SSLContext.getInstance("TLS").apply { init(null,arrayOf(reader),null) }.socketFactory
        (factory.createSocket() as SSLSocket).use { s ->
            s.soTimeout=4500
            s.connect(InetSocketAddress(ip,8883),3500)
            try { s.startHandshake() } catch(_:java.io.IOException) {}
        }
        candidate ?: throw DeviceError("证书未包含可识别的 SN，请尝试局域网发现或手动填写")
    }

    // Accept both broadcasts and multicast. The query is scoped to Bambu printers on the LAN.
    suspend fun listen(ctx:Context,found:(FoundPrinter)->Unit)=withContext(Dispatchers.IO){
        val local=ctx.wifiAddress() ?: throw DeviceError("请先连接打印机所在的 Wi-Fi")
        val wifi=ctx.applicationContext.getSystemService(WifiManager::class.java)
        val lock=wifi.createMulticastLock("BambuPanel.discovery")
        val nic=NetworkInterface.getByInetAddress(InetAddress.getByName(local))
        val end=now()+60000
        try {
            lock.acquire()
            val results=listOf(2021,1990,1900).map { port->async {
                var listening=false
                var joined=false
                var received=0
                var bambu=0
                try {
                    MulticastSocket(null).use { sock ->
                        sock.reuseAddress=true
                        sock.bind(InetSocketAddress(port))
                        sock.soTimeout=450
                        val group=InetSocketAddress("239.255.255.250",port)
                        joined=runCatching {
                            sock.networkInterface=nic
                            sock.joinGroup(group,nic)
                        }.isSuccess
                        if(joined && port==1990) runCatching {
                            // Some firmware only announces periodically. Keep listening even if the query fails.
                            sock.timeToLive=1
                            val query=("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1990\r\n"+
                                "MAN: \"ssdp:discover\"\r\nMX: 2\r\nST: $TYPE\r\n\r\n").toByteArray()
                            sock.send(DatagramPacket(query,query.size,group))
                        }
                        val buf=ByteArray(4096)
                        while(isActive && now()<end){
                            val packet=DatagramPacket(buf,buf.size)
                            try{sock.receive(packet)}catch(_:SocketTimeoutException){continue}
                            val payload=String(buf,0,packet.length)
                            if(payload.startsWith("M-SEARCH ",true))continue
                            if(port!=1900)received++
                            if(!payload.contains(TYPE,true) && !payload.contains("DevModel.bambu.com",true))continue
                            bambu++
                            val item=announcement(packet.address.hostAddress ?: continue,payload) ?: continue
                            withContext(Dispatchers.Main){found(item)}
                        }
                    }
                    listening=true
                }catch(_:java.io.IOException){ /* Keep the other receiver running. */ }
                DiscoveryReport(listening,joined,received,bambu)
            } }.awaitAll()
            if(results.none { it.listening })throw DeviceError("监听端口不可用，请关闭其他打印机应用后重试。")
            results
        } finally { if(lock.isHeld)lock.release() }
    }
}
