package com.daxiaamu.bambumonitor

import java.io.ByteArrayOutputStream
import java.io.File
import java.net.*
import java.security.KeyStore
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.net.ssl.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class CardFtpsTest {
    // Only a loopback listener is used. Both channels authenticate against the
    // temporary certificate, with no dependence on the machine's trust store.
    private fun context(dir:File):SSLContext {
        val key=File(dir,"printer.p12")
        val bin=File(System.getProperty("java.home"),"bin")
        val tool=File(bin,if(File.separatorChar=='\\')"keytool.exe" else "keytool")
        val password="fixture"
        val process=ProcessBuilder(tool.path,"-genkeypair","-alias","printer","-dname","CN=03900A123456789",
            "-keyalg","EC","-storetype","PKCS12","-keystore",key.path,"-storepass",password,"-noprompt")
            .redirectErrorStream(true).start()
        val output=process.inputStream.bufferedReader().use{it.readText()}
        check(process.waitFor()==0){output}
        val keys=KeyStore.getInstance("PKCS12")
        key.inputStream().use{keys.load(it,password.toCharArray())}
        val km=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
        km.init(keys,password.toCharArray())
        val tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tm.init(keys)
        return SSLContext.getInstance("TLS").apply{init(km.keyManagers,tm.trustManagers,null)}
    }

    @Test fun a1BrowseAndReadPlate()=runBlocking {
        val tmp=java.nio.file.Files.createTempDirectory("a1-card").toFile()
        try {
            val p=Printer("192.168.1.23","03900A123456789","12345678")
            p.requireCard(true)
            val zip=ByteArrayOutputStream()
            ZipOutputStream(zip).use{out->
                fun entry(name:String,body:String){
                    out.putNextEntry(ZipEntry("Metadata/"+name))
                    out.write(body.toByteArray())
                    out.closeEntry()
                }
                entry("project_settings.config","""{"printer_model":"Bambu Lab A1"}""")
                for(i in 1..2)entry("plate_$i.gcode","M83\nG1 X10 Y10 Z0.2\nT1\nG1 X100 E2\n")
            }
            val fixture=zip.toByteArray()
            val row="-rw-r--r-- 1 root root ${fixture.size} Jan 31 12:35 支架.gcode.3mf\r\n"
            val tls=context(tmp)
            val local=InetAddress.getLoopbackAddress()
            fun listen()=tls.serverSocketFactory.createServerSocket(0,1,local).apply{soTimeout=10000}
            listen().use{control->listen().use{data->
                val server=async(Dispatchers.IO){
                    val root="drwxr-xr-x 1 root root 0 Jan 31 12:30 cache\r\n"+row
                    for((request,bytes) in listOf("LIST /" to root.toByteArray(),"LIST /cache" to row.toByteArray(),
                        "RETR /cache/支架.gcode.3mf" to fixture)){
                        control.accept().use{conn->
                            conn.soTimeout=8000
                            val reader=conn.inputStream.bufferedReader()
                            val writer=conn.outputStream.bufferedWriter()
                            fun reply(text:String){writer.write(text+"\r\n");writer.flush()}
                            fun expect(line:String,answer:String){assertEquals(line,reader.readLine());reply(answer)}
                            reply("220 Ready")
                            expect("USER bblp","331 Password")
                            expect("PASS 12345678","230 OK")
                            for(command in listOf("PBSZ 0","PROT P","TYPE I"))expect(command,"200 OK")
                            expect("PASV","227 Passive (192,168,1,23,${data.localPort/256},${data.localPort%256})")
                            expect(request,"150 Opening")
                            (data.accept() as SSLSocket).use{
                                it.soTimeout=8000
                                // Like a strict printer, require the authenticated
                                // control session to resume on every passive port.
                                it.enableSessionCreation=false
                                it.startHandshake()
                                assertArrayEquals((conn as SSLSocket).session.id,it.session.id)
                                it.outputStream.write(bytes)
                            }
                            reply("226 Complete")
                        }
                    }
                }
                val card=SdCard(p,tls.socketFactory){
                    object:FtpsSocket(){
                        override fun connect(endpoint:SocketAddress,timeout:Int){
                            val target=endpoint as InetSocketAddress
                            check(target.hostString==p.ip)
                            val port=if(target.port==990)control.localPort else data.localPort.also{check(it==target.port)}
                            super.connect(InetSocketAddress(local,port),timeout)
                            check(getPort()==990)
                            check(super.getInetAddress()==local)
                        }
                    }
                }
                assertEquals(listOf("/cache","/支架.gcode.3mf"),card.list("/").map{it.path})
                val item=card.list("/cache").single()
                val file=File(tmp,"preview.3mf")
                val plates=card.download(item,file){}
                server.await()
                assertArrayEquals(fixture,file.readBytes())
                assertEquals(listOf(1,2),plates.map{it.number})
                assertEquals("Bambu Lab A1",plates.last().model)
                assertNotNull(readModel(file,plates.last()))
                assertTrue(p.canStartFile)
                val r=Report(state="IDLE",kind=p.kind)
                val plan=PrintPlan(item,plates.last(),false,emptyMap())
                val packet=org.json.JSONObject(plan.packet(r,"24")).getJSONObject("print")
                assertEquals("file:///sdcard/cache/支架.gcode.3mf",packet.getString("url"))
                assertEquals("Metadata/plate_2.gcode",packet.getString("param"))
            }}
        }finally{tmp.deleteRecursively()}
    }
}
