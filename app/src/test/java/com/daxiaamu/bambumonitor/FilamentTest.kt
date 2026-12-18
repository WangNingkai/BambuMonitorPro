package com.daxiaamu.bambumonitor

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FilamentTest {
    private val a=Spool(0,"PLA","EE4411")
    private val b=Spool(5,"PETG","55AA88")
    private val job=Report("RUNNING","frame",0,slots=listOf(a,b),tray=0,taskId="10")
    private val bill=listOf(Portion(1,100.0),Portion(2,40.0))
    private fun FilamentBook.left(i:Int=0)=decorate(job).slots[i].remainingGrams!!
    @Test fun transparentSpoolReports(){
        fun Report.update(fields:String)=merge(JSONObject("""{"ams":{"ams":[{"id":"0","tray":[{"id":"0",$fields}]}]}}"""))
        val clear=Report().update(""""tray_type":"PLA","tray_color":"FFFFFF00","remain":40""")
        val reel=clear.slots.single()
        assertTrue(reel.transparent)
        assertEquals("FFFFFF",reel.color)
        assertEquals(Spool(0,"PLA","FFFFFF").stockKey,reel.stockKey)
        assertTrue(clear.update(""""remain":20""").slots.single().transparent)
        assertTrue(clear.update(""""tray_color":"47CDF780"""").slots.single().transparent)
        for(color in listOf("FFFFFFff","FFFFFF","FFFFFFzz")){
            assertFalse(clear.update(""""tray_color":"$color"""").slots.single().transparent)
        }
        assertFalse(clear.update(""""tray_type":"ABS"""").slots.single().transparent)
        assertFalse(clear.update(""""tray_type":""""").slots.single().transparent)
    }
    @Test fun stockTelemetry(){
        val data=JSONObject("""{"support_filament_remain_edit":true,"ams":{"ams":[{"id":"1","tray":[
          {"id":"1","tray_type":"PLA","tray_color":"DEAB00FF","remain":78,"tray_weight":"750","remain_g":521,"tag_uid":"00000A"}
        ]}]}}""")
        val report=Report(state="FINISH").merge(data)
        val spool=report.slots.single()
        assertEquals(5,spool.number)
        assertEquals(521.0,spool.remainingGrams)
        assertEquals(69,spool.remainingPercent)
        assertFalse(report.canWriteWeight(spool))
        val editable=report.merge(json("support_filament_remain_edit_rfid" to true))
        val p=JSONObject(weightPacket(editable,spool,750,320,"123")).getJSONObject("print")
        assertEquals("set_filament_weight",p.getString("command"))
        assertEquals(1,p.getInt("ams_id"))
        assertEquals(1,p.getInt("slot_id"))
        assertEquals(320,p.getInt("remain"))
        assertEquals(750,p.getInt("total"))
        assertThrows(Exception::class.java){weightPacket(report,spool,750,300,"123")}
        assertThrows(Exception::class.java){weightPacket(editable,spool,750,820,"1")}
        assertThrows(Exception::class.java){weightPacket(editable.copy(state="RUNNING"),spool,750,250,"1")}
        val delta=report.merge(JSONObject("""{"ams":{"ams":[{"id":"1","tray":[{"id":"1","remain":72}]}]}}"""))
        assertEquals(540.0,delta.slots.single().remainingGrams)
        val empty=delta.merge(JSONObject("""{"ams":{"ams":[{"id":"1","tray":[{"id":"1","remain_g":0}]}]}}"""))
        assertEquals(0.0,empty.slots.single().remainingGrams)
        val next=delta.merge(JSONObject("""{"ams":{"ams":[{"id":"1","tray":[{"id":"1","tag_uid":"BBB","tray_color":"FA0022"}]}]}}"""))
        assertNull(next.slots.single().remainingGrams)
        assertNull(next.slots.single().remainingPercent)
    }
    @Test fun failedPrintAndRestart(){
        var snapshot=""
        var book=FilamentBook{snapshot=it}
        book.set(a,Stock(1000,310.0))
        book.set(b,Stock(750,25.0))
        val mapped=job.merge(JSONObject("""{"ams_mapping":[0,5]}"""))
        book.observe(mapped.copy(progress=25),1)
        book.attach(book.runId(),bill,mapped)
        assertEquals(285.0,book.left(),.001)
        assertEquals(15.0,book.left(1),.001)
        book=FilamentBook(snapshot){snapshot=it}
        for(p in listOf(25,20,30,30))book.observe(mapped.copy(state="PAUSE",progress=p),2)
        book.observe(mapped.copy(state="FAILED",progress=43),3)
        book.observe(mapped.copy(state="FAILED",progress=0),4)
        assertEquals(267.0,book.left(),.001)
        assertEquals(7.8,book.left(1),.001)
        val restored=FilamentBook(snapshot)
        restored.observe(mapped.copy(state="FINISH",progress=100),5)
        assertEquals(267.0,restored.left(),.001)
        restored.observe(mapped,6)
        restored.attach(restored.runId(),bill,mapped)
        restored.observe(mapped.copy(state="FINISH",progress=98),7)
        assertEquals(167.0,restored.left(),.001)
        assertEquals(0.0,restored.left(1),.001)
    }
    @Test fun lateBillAndCalibration(){
        val book=FilamentBook()
        book.observe(job.copy(progress=31),1)
        book.set(a,Stock(1000,660.0))
        book.observe(job.copy(state="FAILED",progress=45),3)
        val run=book.runId()
        book.attach(run,bill.take(1),job)
        assertEquals(646.0,book.left(),.001)
        book.observe(job.copy(taskId="21",progress=22),4)
        book.attach(run,bill.take(1),job)
        assertEquals(646.0,book.left(),.001)
        book.attach(book.runId(),bill,job)
        assertEquals(646.0,book.left(),.001)
    }
    @Test fun panelPlanAndDeviceMode(){
        val book=FilamentBook()
        book.set(a,Stock(1000,900.0))
        val plan=PrintPlan(CardItem("/frame.gcode.3mf",false,1),Plate(1,slots=2),true,mapOf(1 to b,2 to a))
        book.planned(plan,bill,1)
        book.observe(job.copy(progress=60),2)
        assertEquals(876.0,book.left(),.001)
        book.set(a,null)
        val device=job.copy(slots=listOf(a.copy(grams=752,capacity=1000)))
        book.observe(device.copy(state="FINISH"),3)
        assertEquals(752.0,book.decorate(device).slots.single().remainingGrams)
        book.set(a,Stock(1000,500.0))
        book.observe(job.copy(trayMask=32),4)
        assertNull(book.decorate(job).slots.first().local)
    }
    @Test fun taggedSpoolMoves(){
        val reel=a.copy(uid="abc")
        val book=FilamentBook()
        book.set(reel,Stock(500,220.0))
        val moved=job.copy(slots=listOf(reel.copy(number=4)))
        assertEquals(220.0,book.decorate(moved).slots.single().remainingGrams)
        assertNull(book.decorate(job).slots.first().remainingGrams)
    }
    @Test fun colorSpecificFailedPrint(){
        val scan=UsageScan()
        val text="""; filament used [g] = 40.0, 200.0
M83
T0
M73 P0
G1 E1
M73 P25
G1 E-3
G1 E4
M73 P50
G1 E2
T1
M73 P75
G1 E5
M73 P100
"""
        Toolpath(scan).measure(text.byteInputStream(),null)
        val parts=scan.portions(Plate(0))
        assertEquals(20.0,parts[0].used(50),.001)
        assertEquals(0.0,parts[1].used(50),.001)
        assertEquals(200.0,parts[1].used(100),.001)
        assertEquals(40.0,parts[0].used(100),.001)
        assertTrue(coilRadius(5)<coilRadius(60) && coilRadius(60)<coilRadius(100))
    }
}
