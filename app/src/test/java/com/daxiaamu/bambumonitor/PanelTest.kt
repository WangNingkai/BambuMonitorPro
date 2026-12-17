package com.daxiaamu.bambumonitor

import org.junit.Assert.*
import org.junit.Test
import org.json.*
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PanelTest {
    private val ready=Report(state="FINISH",nozzle=222.0,homeBits=7,amsState=768,tray=0,
        slots=listOf(Spool(0,"PLA","FE4321",90,190,230),Spool(5,"PETG","112233",48,230,260)))
    private fun encode(action:Manual,r:Report=ready)=JSONObject(action.packet(r,"7")).getJSONObject("print")
    @Test fun cooling(){
        val live=ready.merge(json("cooling_fan_speed" to "15","big_fan1_speed" to 0,"big_fan2_speed" to "9"))
        assertEquals(listOf(100,0,60),live.fans)
        assertEquals(listOf(100,100,60),live.merge(json("big_fan1_speed" to 15)).fans)
        for(state in listOf("RUNNING","PAUSE","FINISH","IDLE")){
            val r=live.copy(state=state)
            for(i in 1..3){
                assertEquals("M106 P$i S0\n",encode(Manual.Fan(i,0),r).getString("param"))
                assertEquals("M106 P$i S255\n",encode(Manual.Fan(i,100),r).getString("param"))
                assertEquals("M106 P$i S128\n",encode(Manual.Fan(i,50),r).getString("param"))
            }
            assertEquals("M140 S61\n",encode(Manual.Heat(true,61),r).getString("param"))
        }
        assertNotNull(Manual.Heat(true,0).blocked(live.copy(state="PAUSE")))
        assertTrue(runCatching{Manual.Fan(0,50)}.isFailure)
        assertTrue(runCatching{Manual.Fan(2,101)}.isFailure)
        assertNotNull(Manual.Fan(1,20).blocked(live.copy(state="UNKNOWN")))
    }
    @Test fun reportArrivesBetweenScreenTicks(){
        val base=1_000_000L
        for(period in listOf(400L,500L,600L)){
            var last=base
            for(ms in 0L..60_000L step 13L){
                if(ms+base-last>=997L)last=base+ms
                val tick=base+ms/period*period
                val status=Link(ready,true,at=last)
                assertNull(status.controlBlock(tick))
                assertNull(status.staleBlock(tick))
            }
        }
        val saved=Link(ready,true,at=base)
        assertNull(saved.staleBlock(base+12_000))
        assertNotNull(saved.staleBlock(base+12_001))
        assertNotNull(saved.copy(online=false).staleBlock(base-400))
    }
    @Test fun quietLinkRefresh(){
        assertTrue(needsReport(1,0,0))
        assertFalse(needsReport(12000,5999,1000))
        assertTrue(needsReport(13000,5999,1000))
        assertFalse(needsReport(14000,5999,13000))
        assertFalse(needsReport(89999,89900,1000))
        assertTrue(needsReport(121000,120999,1000))
    }
    @Test fun cardSort(){
        val today=java.time.LocalDate.of(2026,1,12)
        val older=CardItem("/A old.3mf",false,100,"Dec 27 17:05")
        val recent=CardItem("/B NEW.3mf",false,120,"Jan 02 08:10")
        val cache=CardItem("/cache",true,0)
        val items=listOf(older,cache,recent)
        assertEquals(2025,older.fileDate(today)?.year)
        assertEquals(listOf(cache,recent,older),cardRows(items,"",true,today))
        assertEquals(listOf(cache,older,recent),cardRows(items,"",false,today))
        assertEquals(listOf(recent),cardRows(items," new ",true,today))
    }
    @Test fun cardListing(){
        val listing="drwxr-xr-x 1 root root 0 Dec  1 12:30 cache\r\n-rw------- 1 bblp ftp 1536 Jan 31  2026 中文 A.gcode.3mf\r\n"+
            "-rwx------ 1 root root 55 Dec  2 15:33 ../bad.gcode\n-rw------- 1 bblp ftp 433 Feb 14 19:32 timelapse.avi"
        assertEquals(listOf("/cache","/中文 A.gcode.3mf"),Listing.parse("/",listing).map{it.path})
        assertEquals("/cache/job.gcode",Listing.parse("/cache","type=file;size=222;modify=20260401010000; job.gcode").single().path)
        assertFalse(Listing.safe("/../x.3mf"));assertFalse(Listing.safe("/x.gcode\r\nLIST"))
        assertEquals(51208,Listing.passive("227 Entering Passive Mode (192,168,1,2,200,8)."))
        assertTrue(runCatching{Listing.passive("227 (1,2,3,4,0,22)")}.isFailure)
    }
    @Test fun plates(){
        val f=java.io.File.createTempFile("panelslice",".3mf")
        try{
            java.util.zip.ZipOutputStream(f.outputStream()).use{zip->
                fun entry(name:String,body:String){
                    zip.putNextEntry(java.util.zip.ZipEntry("Metadata/"+name))
                    zip.write(body.toByteArray());zip.closeEntry()
                }
                entry("plate_4.gcode","; test")
                entry("plate_2.gcode","; test")
                entry("slice_info.config","""<config><plate><metadata key="index" value="4"/><filament id="2" type="PETG" color="#AABBCC"/></plate></config>""")
                entry("project_settings.config","""{"printer_model":"Bambu Lab P1S","filament_type":["PLA","PETG","PLA"]}""")
            }
            val parsed=Slices.read(f)
            assertEquals(listOf(2,4),parsed.map{it.number})
            assertEquals("AABBCC",parsed.last().materials.single().color)
            val plan=PrintPlan(CardItem("/cache/demo.gcode.3mf",false,5555),parsed.last(),true,mapOf(2 to ready.slots.last()))
            val payload=JSONObject(plan.packet(ready,"55")).getJSONObject("print")
            assertEquals("Metadata/plate_4.gcode",payload.getString("param"))
            assertEquals("file:///sdcard/cache/demo.gcode.3mf",payload.getString("url"))
            assertEquals("[-1,5,-1]",payload.getJSONArray("ams_mapping").toString())
            assertNotNull(plan.blocked(ready.copy(state="RUNNING")))
            assertNotNull(plan.copy(mapping=emptyMap()).blocked(ready))
            assertNotNull(plan.copy(mapping=mapOf(2 to ready.slots.first())).blocked(ready))
            assertNotNull(plan.copy(plate=parsed.last().copy(model="P3C")).blocked(ready))
            assertNotNull(plan.blocked(ready.copy(trayMask=1)))
            val raw=PrintPlan(CardItem("/a.gcode",false,90),Plate(0),false,emptyMap())
            assertEquals("/sdcard/a.gcode",JSONObject(raw.packet(ready,"5")).getJSONObject("print").getString("param"))
        }finally{f.delete()}
    }
    @Test fun jog(){
        for(axis in "XYZ")for(step in listOf(1,-1,10,-10,100,-100)){
            val msg=encode(Manual.Move(axis,step))
            assertEquals("gcode_line",msg.getString("command"))
            val g=msg.getString("param")
            assertTrue("M211 X1 Y1 Z1\n" in g && "G91\n" in g && g.endsWith("M211 R\n"))
            assertEquals(step/10.0,g.substringAfter("G1 $axis").substringBefore(' ').toDouble(),0.001)
        }
        assertEquals("G28\n",encode(Manual.Home).getString("param"))
        assertNotNull(Manual.Move('Z',10).blocked(ready.copy(homeBits=3)))
        assertNotNull(Manual.Move('X',10).blocked(ready.copy(homeBits=null)))
        assertTrue(runCatching{Manual.Move('E',10)}.isFailure)
        assertTrue(runCatching{Manual.Move('X',200)}.isFailure)
    }
    @Test fun manualInterlocks(){
        for(m in listOf(Manual.Move('X',1),Manual.Home,Manual.Feed(5,0),Manual.Heat(false,210),ready.change(5))){
            for(bad in listOf("RUNNING","PAUSE","PREPARE","FAILED","","UNKNOWN"))
                assertTrue(runCatching{encode(m,ready.copy(state=bad))}.isFailure)
            assertNotNull(m.blocked(ready.copy(error=1)))
            assertNotNull(m.blocked(ready.copy(amsState=260)))
        }
        assertNull(Link(ready,true,at=1000).controlBlock(9000))
        assertNotNull(Link(ready,false,at=1000).controlBlock(1000))
        assertNotNull(Link(ready,true,at=1000).controlBlock(14000))
    }
    @Test fun extrusion(){
        for(i in listOf(1,-1,5,-5,10,-10)){
            val m=Manual.Feed(i,0)
            assertTrue(encode(m).getString("param").contains("M83\nG1 E$i F180\n"))
            for(t in listOf(null,30.0,199.9,231.0))assertNotNull(m.blocked(ready.copy(nozzle=t)))
            assertNotNull(m.blocked(ready.copy(tray=5)))
        }
        assertNotNull(Manual.Feed(5,5).blocked(ready.copy(tray=5,nozzle=225.0)))
        assertTrue(runCatching{Manual.Feed(100,0)}.isFailure)
        assertEquals("M104 S220\n",encode(Manual.Heat(false,220)).getString("param"))
        assertEquals("M140 S0\n",encode(Manual.Heat(true,0)).getString("param"))
        assertTrue(runCatching{Manual.Heat(false,290)}.isFailure)
        assertTrue(runCatching{Manual.Heat(true,105)}.isFailure)
    }
    @Test fun actionLabels(){
        assertEquals("确认进料",ready.change(5).confirmLabel)
        assertEquals("确认退料",ready.change(255).confirmLabel)
        assertEquals("确认执行",Manual.Home.confirmLabel)
    }
    @Test fun amsTransfer(){
        val load=encode(ready.change(5))
        assertEquals("ams_change_filament",load.getString("command"))
        assertEquals(1,load.getInt("ams_id"));assertEquals(1,load.getInt("slot_id"));assertEquals(5,load.getInt("target"))
        assertEquals(210,load.getInt("curr_temp"));assertEquals(245,load.getInt("tar_temp"))
        val unload=encode(ready.change(255))
        assertEquals(255,unload.getInt("target"));assertEquals(255,unload.getInt("slot_id"))
        assertNotNull(ready.change(0).blocked(ready))
        assertNotNull(ready.change(2).blocked(ready))
        assertNotNull(ready.change(5).blocked(ready.copy(trayMask=1)))
        assertNotNull(ready.change(5).blocked(ready.copy(tray=255)))
        assertNotNull(ready.change(5).blocked(ready.copy(amsState=null)))
        val empty=ready.copy(tray=255)
        assertEquals(0,encode(empty.change(0),empty).getInt("target"))
        assertNotNull(empty.change(255).blocked(empty))
    }
    @Test fun reportLimits(){
        val r=ready.merge(JSONObject("""{"home_flag":2147483651,"ams_status":259,"ams":{"tray_exist_bits":"21",
        "ams":[{"id":"1","tray":[{"id":"1","nozzle_temp_min":"235","nozzle_temp_max":"255"}]}]}}"""))
        assertEquals(3,r.homeBits);assertTrue(r.busyAms);assertTrue(r.present(5))
        assertEquals(235,r.slots.last().low)
        val changed=r.merge(json("ams_status" to 0))
        assertFalse(changed.busyAms);assertEquals(255,changed.slots.last().high)
        assertEquals(3,changed.homeBits)
    }
    private val fan=Device(name="排气",rule=Rule.AMS,materials=" ABS,ASA",delayMin=10)
    private val active=Report().merge(JSONObject("""{"gcode_state":"RUNNING","mc_percent":29,"nozzle_temper":245.1,
        "ams":{"tray_now":"1","ams":[{"id":"0","tray":[{"id":"0","tray_type":"PLA"},{"id":"1","tray_type":"ABS"}]}]}}"""))

    @Test fun deltaAndRemoval(){
        assertEquals("ABS",active.current)
        val b=active.merge(json("mc_percent" to 31))
        assertEquals(31,b.progress);assertEquals(245.1,b.nozzle)
        assertEquals("PLA",b.merge(json("ams" to json("tray_now" to "0"))).current)
        assertNull(b.merge(JSONObject("""{"ams":{"ams":[{"id":"0","tray":[{"id":"1"}]}]}}""")).current)
        assertNull(b.merge(json("ams" to json("tray_now" to "255"))).current)
        assertNull(b.merge(json("ams" to json("tray_now" to "254"))).current)
    }
    @Test fun fanChangesAndDelay(){
        val rule=Automation()
        fun choose(t:Long,r:Report?)=rule.decide(fan,t,null,r)
        assertNull(choose(0,active.copy(state="IDLE")))
        assertEquals(true,choose(100,active))
        assertNull(choose(200,null))
        assertNull(choose(300,active.copy(tray=255)))
        assertEquals(false,choose(400,active.copy(tray=0)))
        assertEquals(true,choose(500,active.copy(state="PAUSE")))
        val end=active.copy(state="FINISH")
        assertNull(choose(600,end));assertNull(choose(600599,end))
        assertEquals(false,choose(600600,end))
    }
    @Test fun newJobCancelsPendingShutdown(){
        val rule=Automation()
        rule.decide(fan,0,null,active)
        rule.decide(fan,1,null,active.copy(state="FINISH"))
        assertTrue(rule.until!=null)
        assertNull(rule.decide(fan,100,null,active.copy(state="PREPARE")))
        assertNull(rule.until)
        assertEquals(true,rule.decide(fan,600001,null,active))
        assertNull(rule.decide(fan,600002,null,active.copy(state="UNKNOWN")))
    }
    @Test fun presence(){
        val p=PresenceTimer(0)
        assertNull(p.frame(1000,false))
        assertEquals(true,p.frame(11500,true))
        assertEquals(true,p.frame(41499,false))
        assertEquals(false,p.frame(41500,false))
        assertEquals(true,p.frame(42000,true))
        val light=fan.copy(rule=Rule.FACE)
        assertNull(Automation().decide(light,0,null,active))
        assertEquals(true,Automation().decide(light,0,true,null))
    }
    @Test fun printerIdentity(){
        val sn="01P00A123456789"
        assertEquals(sn,PrinterDiscovery.parseSubject("CN=$sn"))
        assertEquals(sn,PrinterDiscovery.parseSubject("O=Printer, CN=$sn.bambulab.com,C=CN"))
        assertNull(PrinterDiscovery.parseSubject("CN=not-a-printer"))
        assertNull(PrinterDiscovery.parseSubject("CN=$sn.example.org"))
        val data="""NOTIFY * HTTP/1.1
Location: 192.168.1.23
NT: urn:bambulab-com:device:3dprinter:1
NTS: ssdp:alive
USN: $sn
DevName.bambu.com: My P1S"""
        val device=PrinterDiscovery.announcement("192.168.1.23",data)
        assertEquals(sn,device?.sn)
        assertEquals("My P1S",device?.label)
        assertTrue(device!!.compatible)
        val p3c=data.replace(sn,"331001234567890ABC")+"\nDevModel.bambu.com: N11"
        val other=PrinterDiscovery.announcement("192.168.1.23",p3c)!!
        assertEquals("P3C",other.modelName)
        assertFalse(other.compatible)
        val p1s=PrinterDiscovery.announcement("192.168.1.23",data+"\nDevModel.bambu.com: C12")!!
        assertTrue(p1s.compatible)
        assertEquals(sn,p1s.sn)
        assertTrue(p1s.copy(sn="").compatible)
        val c12=data.replace("NTS: ssdp:alive\n","").replace("Location:", "HOST: 239.255.255.250:1900\nLocation:")+"\nDevModel.bambu.com: C12"
        assertEquals(p1s,PrinterDiscovery.announcement("192.168.1.23",c12.replace("\n","\r\n")))
        assertNull(PrinterDiscovery.announcement("192.168.1.24",c12))
        assertNull(PrinterDiscovery.announcement("192.168.1.23",c12+"\nNTS: ssdp:byebye"))
        val reply=data.replace("NOTIFY * HTTP/1.1","HTTP/1.1 200 OK").replace("NT: ","ST: ").replace("NTS: ssdp:alive","EXT:")
        assertEquals(device,PrinterDiscovery.announcement("192.168.1.23",reply+"\u0000"))
        assertNull(PrinterDiscovery.announcement("192.168.1.23",reply.replace("200 OK","400 Bad Request")))
        assertNull(PrinterDiscovery.announcement("192.168.1.24",data))
        assertNull(PrinterDiscovery.announcement("192.168.1.23",data.replace("3dprinter","tv")))
        assertNull(PrinterDiscovery.announcement("192.168.1.23",data.replace("alive","byebye")))
    }
    @Test fun autoPairing()=kotlinx.coroutines.runBlocking {
        val found=FoundPrinter("192.168.1.23","01P00A123456789","P1S")
        val typed=Printer(ip=found.ip,code="12345678")
        assertTrue(typed.canIdentify)
        assertFalse(typed.ready)
        val resolved=typed.resolveSerial { address-> assertEquals(found.ip,address);found.sn }
        assertTrue(resolved.ready)
        assertEquals(resolved,resolved.resolveSerial { error("already selected") })
        assertEquals(resolved,resolved.select(found))
        assertEquals("",resolved.select(found.copy(ip="192.168.1.24")).code)
        assertEquals("",resolved.select(found.copy(sn="01P00A123456780")).code)
        assertFalse(typed.copy(code="").canIdentify)
        assertTrue(runCatching { typed.resolveSerial { "" } }.isFailure)
    }
    @Test fun input(){
        assertTrue(privateIp("192.168.1.1"));assertTrue(privateIp("172.31.2.1"))
        for(s in listOf("example.org","192.168.1.999","172.32.0.14","10.0.1.0/path","8.8.8.8","127.0.0.1")) assertFalse(privateIp(s))
        assertFalse(Home.valid("http://internet.invalid"))
        assertTrue(Home.valid("http://192.168.2.2:8123"))
        assertFalse(Home.valid("https://username:pass@example.org"))
    }
    @Test fun configRoundTrip(){
        val c=Config(Printer("10.0.0.10","A00123456789","12345678"),listOf(fan,Device(route=Route.HA,id="light.a")),true)
        assertEquals(c,Config.decode(c.encode()))
    }
    @Test fun video(){
        val auth=Commands.cameraAuth("abcdefgh")
        assertEquals(80,auth.size);assertEquals("bblp",String(auth,16,4));assertEquals("abcdefgh",String(auth,48,8))
        val bytes=byteArrayOf(-1,-40,1,2,3,-1,-39)
        val header=ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putInt(bytes.size).array()
        assertArrayEquals(bytes,Commands.jpeg(DataInputStream((header+bytes).inputStream())))
        assertTrue(runCatching { Commands.jpeg(DataInputStream(ByteArray(16).inputStream())) }.isFailure)
    }
    @Test fun commands(){
        assertEquals("chamber_light",JSONObject(Commands.make("ledctrl","on")).getJSONObject("system").getString("led_node"))
        assertEquals("pause",JSONObject(Commands.make("pause")).getJSONObject("print").getString("command"))
        assertTrue(runCatching { Commands.make("print_speed","0") }.isFailure)
    }
    @Test fun localPackets(){
        val codec=MiLan("00112233445566778899aabbccddeeff")
        val packet=codec.pack(ByteArray(32),json("id" to 3,"result" to JSONArray().put(json("code" to 0,"value" to false))))
        assertFalse(readResult(codec.unpack(packet,3).getJSONArray("result"),null))
        assertTrue(runCatching { codec.unpack(packet,4) }.isFailure)
        packet[31]=(packet[31].toInt() xor 1).toByte()
        assertTrue(runCatching { codec.unpack(packet,3) }.isFailure)
    }
    @Test fun cloudPacket(){
        val enc=MiEnvelope("AQIDBA==",ByteArray(12))
        val data="面板".toByteArray()
        assertArrayEquals(data,enc.crypt(enc.crypt(data)))
        assertFalse(property(fan,null).has("value"))
        assertEquals(false,property(fan,false).getBoolean("value"))
    }
}
