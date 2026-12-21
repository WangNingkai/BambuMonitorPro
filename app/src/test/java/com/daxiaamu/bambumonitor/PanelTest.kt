package com.daxiaamu.bambumonitor

import org.junit.Assert.*
import org.junit.Test
import org.json.*
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PanelTest {
    @Test fun deviceOrderSurvivesReloadWithDuplicateNamesAndMixedRoutes(){
        val devices=listOf(Device(name="灯",route=Route.HA,id="light.1",rule=Rule.PERSON),
            Device(name="灯",route=Route.LAN,id="local"),
            Device(name="打印间",route=Route.MI,model="xiaomi.sensor_ht.mini",id="meter"),
            Device(name="风扇",route=Route.MI,rule=Rule.AMS,id="fan",materials="ABS"))
        val moved=devices.moving(0,3).moving(1,0)
        val reload=Config.decode(Config(devices=moved).encode())
        assertEquals(listOf(devices[2],devices[1],devices[3],devices[0]),reload.devices)
        assertEquals("light.1",devices.first().id)
    }
    @Test fun meterSpecsSurviveConfigAndCannotToggle(){
        assertEquals(104,hygrometers.size)
        val d=Device(route=Route.MI,id="test",model="xiaomi.sensor_ht.3prog",rule=Rule.PERSON)
        assertEquals(Hygrometer(7,1001,1002),Config.decode(Config(devices=listOf(d)).encode()).devices.single().meter)
        assertTrue(d.isMeter)
        assertFalse(d.copy(route=Route.HA).isMeter)
        assertFalse(d.copy(model="zhimi.fan.1").isMeter)
        assertEquals(d.identity,d.copy(pi=5).identity)
        assertNull(Automation().decide(d,42,true,null))
        assertThrows(DeviceError::class.java){Xiaomi("{}").state(d,true)}
        assertThrows(DeviceError::class.java){Xiaomi("{}").state(d,false)}
    }
    @Test fun cloudMeterBatchUsesExactDeviceAndProperty(){
        val a=Device(route=Route.MI,id="a",model="miaomiaoce.sensor_ht.t2")
        val b=Device(route=Route.MI,id="b",model="kongke.sensor_ht.humi")
        val c=Device(route=Route.MI,id="c",model="miaomiaoce.sensor_ht.t6")
        val readings=readClimates(listOf(a,b,c,Device(route=Route.MI,id="light"))){req->
            assertEquals(1,req.getInt("datasource"))
            val params=req.getJSONArray("params").objects()
            assertEquals(6,params.size)
            assertTrue(params.none{it.has("value")})
            assertEquals(listOf(1,2,2,1,1001,1008),params.map{it.getInt("piid")})
            assertEquals(listOf(2,2,2,2,3,3),params.map{it.getInt("siid")})
            val values=listOf(-5.2,0,"22.5","100",21,46.5)
            JSONArray(params.mapIndexed{i,p->p.put("code",0).put("value",values[i]).put("updateTime",1700000000)}.reversed())
        }
        assertEquals("-5.2°C   0%",readings[a.key]?.compact)
        assertEquals("22.5°C   100%",readings[b.key]?.compact)
        assertEquals("21.0°C   46.5%",readings[c.key]?.compact)
        assertEquals(1700000000000L,readings[c.key]?.reported)
    }
    @Test fun missingValuesAreNotZeroAndOneBadDeviceDoesNotHideOthers(){
        val ds=(0..9).map{Device(route=Route.MI,id=it.toString(),model="lumi.weather.v1")}
        var calls=0
        val results=readClimates(ds){req->
            calls++
            if(calls==2)throw java.io.IOException()
            val rows=req.getJSONArray("params").objects()
            JSONArray(listOf(rows[0].put("code",0).put("value",0),rows[1].put("code",0).put("value",101),
                rows[2].put("code",0).put("value",true),rows[3].put("code",-1).put("value",0),
                rows[4].put("code",0).put("value","NaN"),rows[5].put("code",0).put("value",50)))
        }
        assertEquals(2,calls)
        assertEquals(10,results.size)
        assertEquals("0.0°C   —%",results[ds[0].key]?.compact)
        assertFalse(results.getValue(ds[1].key).available)
        assertEquals("—°C   50%",results[ds[2].key]?.compact)
        assertFalse(results.getValue(ds.last().key).available)
    }
    @Test fun rackSlotReportsAndDeltas(){
        assertEquals(listOf(listOf(1,3,5),listOf(0,2,4,6)),Rack.P3C.rows)
        assertEquals(listOf(listOf(1,3,5,7),listOf(0,2,4,6,8)),Rack.H3C.rows)
        for(layout in Rack.entries){
            val first=layout.base
            val last=first+layout.count-1
            val wire=(layout.unit shl 8)+layout.count-1
            val trays=JSONArray(List(layout.count){i->json("id" to i.toString(),"tray_type" to if(i==0)"ABS" else "PLA",
                "tray_color" to "AABBCCFF","remain" to 57,"tray_weight" to 1000)})
            fun frame(t:JSONArray)=json("ams" to json("ams_exist_bits" to "0","tray_exist_bits" to "0",
                "ams" to JSONArray().put(json("id" to layout.unit.toString(),"tray" to t,
                    "zone_info" to JSONArray().put(json("zone_id" to 0,"humidity_raw" to "23","temp" to 29.5))))))
            val raw=frame(trays).put("mapping",JSONArray(listOf(wire,65535)))
            raw.put("device",json("extruder" to json("info" to JSONArray().put(json("id" to 0,"snow" to wire)))))
            val r=Report().merge(raw)
            assertEquals(layout,Printer(serial=layout.prefix+"000000000000").rack)
            assertEquals(layout,r.rack)
            assertEquals(listOf(layout.unit),r.amsUnits)
            assertEquals((first..last).toList(),r.unitSlots(layout.unit))
            assertEquals(last,r.tray)
            assertEquals(listOf(last,255),r.mapping)
            assertEquals("PLA",r.current)
            assertEquals(23,r.amsHumidity[layout.unit]?.percent)
            assertEquals(29.5,r.amsTemps[layout.unit])
            assertTrue(r.hasReel(last))
            assertEquals(570.0,r.slots.last().remainingGrams)
            assertFalse(r.canWriteWeight(r.slots.last()))
            val packet=JSONObject(weightPacket(r.copy(editWeight=true,state="IDLE"),r.slots.last(),1000,220,"1")).getJSONObject("print")
            assertEquals(layout.unit,packet.getInt("ams_id"))
            assertEquals(layout.count-1,packet.getInt("slot_id"))
            val change=r.merge(frame(JSONArray().put(json("id" to layout.count-1,"remain" to 52))))
            assertEquals(52,change.slots.last().remain)
            assertEquals("AABBCC",change.slots.last().color)
            assertEquals("ABS",change.merge(json("ams" to json("tray_now" to "0"))).current)
            val clear=change.merge(frame(JSONArray().put(json("id" to layout.count-1,"tray_type" to ""))))
            assertFalse(clear.hasReel(last))
            assertNull(clear.current)
            assertTrue(clear.hasReel(first))
            assertTrue(clear.merge(frame(JSONArray())).slots.isEmpty())
        }
    }
    @Test fun emptyRackPlaceholdersAndUnmeasuredSpools(){
        val report=Report().merge(JSONObject("""{"ams":{"tray_now":"2","ams":[{"id":"33","tray":[
            {"id":"2","tray_type":"PETG","tray_weight":1000,"remain_g":0,"remain":0},
            {"id":"3","tray_type":"PLA","tray_weight":1000,"remain_g":0,"remain":75},
            {"id":"4","tray_type":"PLA-S","tray_weight":500,"remain_g":486},
            {"id":"5","tray_type":"","tray_color":"00000000","remain_g":-1,"remain":-1},
            {"id":"6","tray_type":"","tray_color":"000000FF","remain_g":0,"remain":0}
        ]}]}}"""))
        assertEquals("PETG",report.current)
        assertTrue(report.hasReel(39))
        assertNull(report.filament?.remainingGrams)
        assertNull(report.filament?.remainingPercent)
        assertEquals(750.0,report.slots[1].remainingGrams)
        assertEquals(486.0,report.slots[2].remainingGrams)
        assertFalse(report.hasReel(42))
        assertFalse(report.hasReel(43))
        val book=FilamentBook()
        book.set(report.slots.first(),Stock(1000,0.0))
        assertEquals(0.0,book.decorate(report).filament?.remainingGrams)
    }
    @Test fun extraSlotsKeepUnitAndIndex(){
        fun group(unit:Int,slot:Int)=json("id" to unit,"tray" to JSONArray().put(json("id" to slot,"tray_type" to "PETG")))
        val r=Report().merge(json("ams" to json("ams" to JSONArray(listOf(group(0,4),group(1,0),group(33,4),group(44,4),group(128,0))))))
        assertEquals(5,r.slots.size)
        assertEquals(4,slotNumber(1,0))
        assertEquals(41,slotNumber(33,4))
        assertEquals(5,r.unitSlots(0).size)
        assertEquals(44,slotUnit(r.unitSlots(44).single()))
        assertEquals(4,slotIndex(r.unitSlots(44).single()))
        assertEquals(128,r.unitSlots(128).single())
        assertTrue(r.slots.all{r.hasReel(it.number)})
        val delta=r.merge(json("ams" to json("ams_exist_bits" to "1")))
        assertFalse(delta.hasReel(4))
        assertTrue(delta.hasReel(41))
        assertEquals("T5",slotName(41))
    }
    // A 144 mm grille, with 0.8 mm gaps, a narrow lip and four hollow bosses.
    private fun grille()=buildString {
        append("M83\n; LINE_WIDTH: 0.4\n; LAYER_HEIGHT: 0.2\n")
        fun box(x:Double,y:Double,w:Double,h:Double) {
            append("G0 X$x Y$y\nG1 X${x+w} E1\nG1 Y${y+h} E1\nG1 X$x E1\nG1 Y$y E1\n")
        }
        repeat(100){ k->
            append("; CHANGE_LAYER\nG0 Z${(k+1)*.2}\n")
            if(k<28) {
                repeat(10){i->val d=i*.4;box(20+d,20+d,144-2*d,78-2*d)}
                for(i in 0 until 56) {
                    for(j in 0..1) box(42+i*1.8+j*.4,24+j*.4,.6-j*.4,70-j*.8)
                }
                for(i in 0 until 45)for(x in listOf(24.0,142.0))
                    append("G0 X${x+i*.4} Y24\nG1 Y94 E1\n")
            }
            if(k in 28..34)repeat(3){i->val d=i*.4;box(21+d,21+d,142-2*d,76-2*d)}
            if(k>=28)for(x in listOf(33,151))for(y in listOf(34,84))
                repeat(if(k>86)10 else 6){i->
                    val r=4.0+i*.4
                    append("G0 X${x+r} Y$y\nG3 I-$r J0 E1\n")
                }
        }
    }
    @Test fun filamentBuffersKeepToolsGapsAndPrintBoundary(){
        // Three identical walls, followed by a new tool and a vertical gap.
        val paths=Extrusions.allocate(5)!!
        for(i in listOf(1,2,3,4,6))
            paths.add(10.0,10.0,30.0,10.0,i*.2,.42,.2,if(i<=3)0 else 1)
        val all=paths.geometry().apply{compact(paths.levels-1)}
        assertEquals(3,all.count)
        assertEquals(3,all.printed(paths.levels-1))
        val partial=paths.geometry().apply{compact(0)}
        assertEquals(4,partial.count)
        assertEquals(1,partial.printed(0))
        assertEquals(0,partial.printed(-1))
        val buf=partial.vertices(0,4,intArrayOf(0x123456,0x88aabb))
        assertEquals(4*8*16,buf.remaining())
        assertEquals(0x12,buf.get(12).toInt() and 255)
        assertEquals(0x88,buf.get(2*8*16+12).toInt() and 255)
        // The next wall starts exactly at the surface of the printed part.
        assertEquals(buf.getShort(4*16+4),buf.getShort(8*16+4))
        assertTrue(buf.getShort(3*8*16+4)>buf.getShort((2*8+4)*16+4))
        val indices=PrintGeometry.indices(PrintGeometry.BATCH).asShortBuffer()
        assertEquals(8192*36,indices.remaining())
        assertEquals(65535,indices.get(indices.limit()-1).toInt() and 65535)
    }

    @Test fun previewGrille(){
        val part=parseModel(grille())!!
        assertEquals(100,part.layerTop.size)
        val cut=part.level(28,100,null)
        val mesh=part.paths.geometry()
        val before=mesh.vertexBytes
        mesh.compact(cut)
        assertTrue(mesh.vertexBytes<before)
        assertTrue(mesh.printed(cut) in 1 until mesh.count)
        val normal=mesh.unitsPerPixel(1200,760,0f,1.52f,1f)
        assertEquals(normal/3.5,mesh.unitsPerPixel(1200,760,0f,1.52f,3.5f),1e-8)
        // Cross the uploaded prism footprints through the middle of the grille.
        val intervals=mutableListOf<Pair<Int,Int>>()
        val stride=PrintGeometry.STRIDE
        for(i in 0 until mesh.printed(cut) step PrintGeometry.BATCH){
            val n=minOf(mesh.printed(cut)-i,PrintGeometry.BATCH)
            val buf=mesh.vertices(i,n,intArrayOf(0x55d6bd))
            for(j in 0 until n){
                val corners=(0..3).map{(j*8+it)*stride}
                if(corners.minOf{buf.getShort(it+2).toInt()}<=0 && corners.maxOf{buf.getShort(it+2).toInt()}>=0)
                    intervals+=corners.minOf{buf.getShort(it).toInt()} to corners.maxOf{buf.getShort(it).toInt()}
            }
        }
        var end=Int.MIN_VALUE
        var slots=0
        for((x0,x1) in intervals.sortedBy{it.first}){
            if(end!=Int.MIN_VALUE && x0-end>200)slots++
            end=maxOf(end,x1)
        }
        assertEquals(55,slots)
    }

    @Test fun monitorViewsAndProgress(){
        for(page in MonitorPage.entries){
            assertEquals(page,page.turn(1).turn(1).turn(1))
            assertEquals(page,MonitorPage.read(page.name))
            assertEquals(page,page.turn(1).turn(-1))
        }
        assertNull(MonitorPage.read("unknown"))
        val part=parseModel("M83\nG1 X20 Y20\n; CHANGE_LAYER\nG1 X30 E1 Z0.2\n; CHANGE_LAYER\nG1 X20 E1 Z0.6\n; CHANGE_LAYER\nG1 X30 E1 Z1.0")!!
        assertEquals(0,part.level(1,3,90))
        assertEquals(part.lastLevel,part.level(3,3,100))
        assertEquals(80,part.level(2,3,20))
        assertEquals(-1,part.level(0,3,90))
    }

    @Test fun demoPlatesHaveRealLayerCuts(){
        for(which in 0..3){
            val model=DemoModels.sample(which)!!
            assertTrue(model.layerTop.asList().zipWithNext().all{it.second>it.first})
            val cut=model.level(null,null,50)
            val mesh=model.paths.geometry().apply{compact(cut)}
            assertTrue(mesh.printed(cut) in 1 until mesh.count)
            assertEquals(mesh.count,mesh.printed(model.lastLevel))
            assertTrue(mesh.vertexBytes<12*1024*1024)
        }
    }

    @Test fun modelFrontFollowsDrag(){
        val front=ViewAngle(0f,0f)
        assertTrue(front.drag(18f,0f,320,240).yaw<0f)
        assertTrue(front.drag(-18f,0f,320,240).yaw>0f)
        assertTrue(front.drag(0f,18f,320,240).pitch>0f)
        assertTrue(front.drag(0f,-18f,320,240).pitch<0f)
    }

    @Test fun thinArcPerimetersAreContinuous(){
        val model=parseModel(buildString{
            append("M83\n")
            repeat(340){k->
                val r=44+kotlin.math.sin(k*.018)*6
                append("; CHANGE_LAYER\nG0 Z${k*.2+.2}\nG0 X${120+r} Y120\nG2 I-$r J0 E3\n")
            }
        })!!
        val mesh=model.paths.geometry()
        val n=mesh.printed(model.layerTop.first())
        val buf=mesh.vertices(0,n,intArrayOf(0x53d9c2))
        assertTrue(n>=96)
        for(i in 0 until n){
            val current=i*8*PrintGeometry.STRIDE
            val next=(i+1)%n*8*PrintGeometry.STRIDE
            for(axis in 0..1){
                assertEquals(buf.getShort(current+3*PrintGeometry.STRIDE+2*axis),buf.getShort(next+2*axis))
                assertEquals(buf.getShort(current+2*PrintGeometry.STRIDE+2*axis),buf.getShort(next+PrintGeometry.STRIDE+2*axis))
            }
        }
    }

    @Test fun unavailablePreviewDoesNotAdvertiseRotation(){
        assertNull(Extrusions.allocate(1_500_001))
        val print=DemoModels.sample(1)!!
        val preview=ModelPreview(Plate(1,thumb=byteArrayOf(1)),print)
        assertTrue(preview.interactive)
        preview.issue="当前无法显示 3D 预览"
        assertTrue(preview.available)
        assertFalse(preview.interactive)
        assertEquals("切片预览",preview.status)
        val raw=ModelPreview(Plate(0),print)
        raw.issue=preview.issue
        assertFalse(raw.available)
        assertEquals(preview.issue,raw.status)
    }

    @Test fun ongoingPrinterNotification(){
        val running=Link(Report("RUNNING","private.3mf",68,48),online=true)
        assertEquals("打印中 · 68% · 剩余 48 分钟",running.printNotice().text)
        assertEquals("已暂停 · 68% · 剩余 48 分钟",running.copy(report=running.report.copy(state="PAUSE")).printNotice().text)
        assertEquals(PrintNotice("已完成"),running.copy(report=running.report.copy(state="FINISH")).printNotice())
        assertEquals(PrintNotice("正在重试"),running.copy(online=false,message="正在重试").printNotice())
        assertEquals(PrintNotice("准备中"),Link(Report("PREPARE",progress=101,left=-1),true).printNotice())
    }
    @Test fun legacyMonitorSwitchIsIgnored(){
        val paired=Config(printer=Printer("192.168.1.23","DEMO12345678901","12345678"),
            detect=false,screenDelay=ScreenDelay.ONE_MINUTE)
        for(enabled in listOf(false,true)){
            val legacy=JSONObject(paired.encode()).put("monitor",enabled)
            val restored=Config.decode(legacy.toString())
            assertEquals(paired,restored)
            assertTrue(restored.printer.ready)
            assertFalse(JSONObject(restored.encode()).has("monitor"))
        }
        assertFalse(Config.decode("""{"monitor":true}""").printer.ready)
    }
    @Test fun internalHistoryRequiresSafeSliceAndExactPlate(){
        val source=json("file_lists" to JSONArray(listOf(
            json("path" to "/userdata/model/history/支架.3mf","size" to 1200),
            json("path" to "/userdata/model/history/../other.3mf","size" to 100),
            json("path" to "/media/usb0/支架.3mf","size" to 100),
            json("path" to "/userdata/model/history/unknown.gcode","size" to 100),
            json("path" to "/userdata/model/history/missing.3mf","size" to 0))))
        val files=historyItems(source)
        val item=files.single()
        assertTrue(item.internalStorage)
        val r=Report(name="支架",state="FINISH",gcodeFile="/data/Metadata/plate_2.gcode",rack=Rack.P3C)
        assertEquals(item,r.modelKey().reprintFile(files))
        val plan=reprintPlan(item,Plate(2),r,null)
        val print=JSONObject(plan.packet(r,"1",r.reprintKey())).getJSONObject("print")
        assertEquals("brtc://emmc/支架.3mf",print.getString("url"))
        assertEquals("Metadata/plate_2.gcode",print.getString("param"))
        val binary=byteArrayOf(10,32,0,10,123,-1)
        for(separator in listOf("\n\n","\r\n\r\n")){
            val data=(json("name" to "a}b{c","result" to 1).toString()+separator).toByteArray()+binary
            val (head,pos)=mediaHeader(data)
            assertEquals(1,head.getInt("result"))
            assertArrayEquals(binary,data.copyOfRange(pos,data.size))
        }
        assertThrows(DeviceError::class.java){mediaHeader("{".toByteArray())}
    }

    @Test fun repeatNeedsAnUnambiguousFileAndPlate(){
        val item=CardItem("/cache/支架.gcode.3mf",false,350)
        val other=item.copy(path="/支架.gcode.3mf")
        val key=ModelKey("支架","Metadata/plate_2.gcode",2,"15",123L)
        assertEquals(item,key.reprintFile(listOf(item)))
        assertNull(key.reprintFile(listOf(item,other)))
        assertNull(key.reprintFile(listOf(item.copy(path="/cache/支架.gcode"))))
        assertNull(key.copy(index=3).reprintFile(listOf(item)))
        val direct=key.copy(file="ftp://cache/支架.gcode.3mf")
        assertEquals(item,direct.reprintFile(listOf(item,other)))
        assertNull(direct.reprintFile(listOf(other)))
        assertNull(direct.copy(file="/sdcard/../支架.gcode.3mf").reprintFile(listOf(other)))
        val plates=listOf(Plate(1),Plate(2))
        assertEquals(2,key.select(plates)?.number)
        assertNull(key.copy(file="",index=null).select(plates))
    }

    @Test fun repeatUsesLiveSlotsAndOriginalSettings(){
        val item=CardItem("/cache/支架.gcode.3mf",false,350)
        val plate=Plate(2,listOf(Material(1,"PLA","ABCDEF"),Material(3,"PETG","555555")),3)
        for(rack in Rack.entries){
            val slots=listOf(Spool(rack.base,"PLA","ABCDEF"),Spool(rack.base+2,"PETG","555555"))
            val r=Report(state="FINISH",name="支架",amsState=0,rack=rack,slots=slots,mapping=listOf(0,-1,2))
            val plan=reprintPlan(item,plate,r,null)
            assertNull(plan.blocked(r))
            assertEquals(slots[1],plan.mapping[3])
            val packet=JSONObject(plan.packet(r,"1")).getJSONObject("print")
            assertEquals("Metadata/plate_2.gcode",packet.getString("param"))
            assertEquals(rack.unit,packet.getJSONArray("ams_mapping2").getJSONObject(2).getInt("ams_id"))
            assertEquals(2,packet.getJSONArray("ams_mapping2").getJSONObject(2).getInt("slot_id"))
            assertNotNull(plan.blocked(r.copy(state="RUNNING")))
            assertNotNull(plan.blocked(r.copy(state="PAUSE")))
            assertNotNull(plan.blocked(r.copy(amsState=256)))
            assertNotNull(plan.blocked(r.copy(slots=slots.take(1))))
            assertNotNull(plan.blocked(r.copy(error=15)))
            val stopped=r.copy(state="FAILED")
            val key=stopped.reprintKey()
            assertNotNull(plan.blocked(stopped))
            assertNull(plan.blocked(stopped,key))
            assertNotNull(plan.blocked(stopped.copy(error=1234),key))
            assertNotNull(plan.blocked(stopped.copy(amsState=256),key))
            assertNotNull(plan.blocked(stopped.copy(taskId="new"),key))
            assertNotNull(plan.blocked(stopped.copy(state="RUNNING"),key))
            assertThrows(IllegalStateException::class.java){plan.packet(stopped.copy(error=1234),"2",key)}
            assertNotEquals(r.reprintKey(),r.copy(taskId="new").reprintKey())
            assertNotEquals(r.reprintKey(),r.copy(connectionId=4).reprintKey())
            val last=plan.copy(level=false,timelapse=true)
            val restored=reprintPlan(item,plate,r.copy(mapping=emptyList()),last)
            assertEquals(last,restored)
            val book=FilamentBook()
            book.planned(last,emptyList(),1000)
            assertNull(book.confirmedPlan)
            book.observe(r.copy(state="RUNNING",plateIndex=2),1100)
            book.observe(r,1200)
            assertEquals(last,book.confirmedPlan)
            book.observe(r.copy(state="PREPARE",name="test"),1250)
            assertNull(book.confirmedPlan)
        }
    }

    @Test fun repeatDoesNotGuessAmbiguousMaterial(){
        val item=CardItem("/test.3mf",false,350)
        val plate=Plate(2,listOf(Material(1,"PLA","ABCDEF")),1)
        val r=Report(state="IDLE",kind=PrinterKind.P1S,slots=listOf(Spool(0,"PLA","ABCDEF"),Spool(1,"PLA","ABCDEF")),amsState=0)
        assertNotNull(reprintPlan(item,plate,r,null).blocked(r))
        assertFalse(reprintPlan(item,plate,r.copy(mapping=listOf(-1)),null).ams)
        val raw=reprintPlan(item.copy(path="/test.gcode"),Plate(0),r,null)
        assertEquals("gcode_file",JSONObject(raw.packet(r,"2")).getJSONObject("print").getString("command"))
    }

    @Test fun modelSource(){
        val files=listOf(CardItem("/cache/支架.gcode.3mf",false,43),CardItem("/cache/另一件.3mf",false,71))
        val old=Report(state="FINISH",name="旧文件",plateIndex=3,gcodeFile="/旧文件.3mf")
        val job=old.merge(json("gcode_state" to "RUNNING","subtask_name" to "支架"))
        assertNull(job.plateIndex)
        assertEquals("",job.gcodeFile)
        assertEquals(files[0],job.modelKey().locate(files))
        assertNull(job.modelKey().locate(files+CardItem("/支架.3mf",false,90)))
        val plates=listOf(Plate(1),Plate(2))
        assertNull(job.modelKey().select(plates))
        val r=job.merge(json("gcode_file" to "Metadata/plate_2.gcode")).merge(json("mc_percent" to 55))
        assertEquals(files[0],r.modelKey().locate(files))
        assertEquals(2,r.modelKey().select(plates)?.number)
        assertNull(r.modelKey().select(listOf(Plate(1))))
        val sub=r.merge(json("gcode_file" to "file:///sdcard/cache/支架.gcode.3mf","plate_idx" to "2"))
        assertEquals("/cache",sub.modelKey().directory)
        assertEquals(files[0],sub.modelKey().locate(files))
        assertNull(sub.copy(gcodeFile="/sdcard/../../x.gcode").modelKey().directory)
        val sent=SentModel(files[0],ModelPreview(Plate(2)),1000)
        assertTrue(sent.matches(sub.modelKey(),2000))
        assertFalse(sent.matches(sub.copy(plateIndex=1).modelKey(),2000))
        assertFalse(sent.matches(sub.modelKey(),130000))
    }
    private fun parseModel(s:String)=Toolpath().build{s.byteInputStream()}
    @Test fun deposition(){
        val prelude="M83\nG1 X1 Y1 Z0.2\nG1 X250 E12\n; CHANGE_LAYER\n; FEATURE: Skirt\nG1 Y250 E12\n; FEATURE: Outer wall\n"
        val square="G0 X100 Y100\nG1 X125 E1\nG1 Y125 E1\nG1 X100 E1\nG1 Y100 E1\n"
        val part=parseModel(prelude+square+"G1 X220 Y220 E-0.5\nG0 X255 Y255")!!
        assertEquals(25.42f,part.paths.geometry().sx/200,.001f)
        assertEquals(25.42f,part.paths.geometry().sy/200,.001f)
        assertEquals(0,part.lastLevel)
        assertNull(parseModel("G28\nG1 X10 Y10\nG1 Y20 E-1\n"))
        val abs=parseModel("M82\nG92 E0\nG0 X1 Y1\nG1 X26 E1\nG1 Y220 E0.2\n")!!
        assertEquals(.42f,abs.paths.geometry().sy/200,.001f)
        val circle=parseModel("G90\nM83\nG1 X120 Y100 Z0.2\nT2\nG2 I-20 J0 E4")!!
        assertEquals(40.42f,circle.paths.geometry().sy/200,.02f)
        verifyBlueTool(circle)
        val rel=parseModel("G90\nM83\nG0 X50 Y50\nG91\nG1X10E1\nG1Y10E1")!!
        assertEquals(rel.paths.geometry().sx,rel.paths.geometry().sy)
    }
    private fun verifyBlueTool(model:PrintModel){
        val mesh=model.paths.geometry()
        assertTrue(mesh.count>0)
        val buf=mesh.vertices(0,mesh.count,intArrayOf(0xff0000,0x00ff00,0x0000ff))
        for(i in 12 until buf.limit() step PrintGeometry.STRIDE){
            assertEquals(0,buf.getShort(i).toInt())
            assertEquals(255,buf.get(i+2).toInt() and 255)
        }
    }
    @Test fun slicedPreview()=kotlinx.coroutines.runBlocking{
        val tmp=java.io.File.createTempFile("preview",".3mf")
        try{
            java.util.zip.ZipOutputStream(tmp.outputStream()).use{zip->
                for(i in 1..2){
                    zip.putNextEntry(java.util.zip.ZipEntry("Metadata/plate_$i.gcode"))
                    zip.write(("M83\nG1 X10 Y10 Z0.2\nT$i\nG1 X100 E2\n").toByteArray())
                    zip.closeEntry()
                }
            }
            val plates=Slices.read(tmp)
            val parsed=readModel(tmp,plates[1])!!
            verifyBlueTool(parsed)
            assertNull(readModel(tmp,Plate(3)))
            assertEquals(1,parsed.paths.geometry().count)
        }finally{tmp.delete()}
    }
    private val t=1_800_000_000_000L
    @Test fun timingSurvivesPauseAndRestart(){
        var saved:String?=null
        var writes=0
        fun session()=PrintTracker(saved,t+900000){saved=it;writes++}
        val tracker=session()
        val run=Report("RUNNING","vase")
        tracker.update(Report("IDLE"),json(),t-1000,false)
        tracker.update(run.copy(state="PREPARE"),json(),t,true)
        tracker.update(run,json(),t+45000,true)
        tracker.update(run.copy(state="PAUSE"),json(),t+90000,true)
        val after=session()
        assertEquals(t,after.update(run,json(),t+120000,false).start)
        val done=run.copy(state="FINISH")
        val timing=after.update(done,json(),t+200000,true)
        assertEquals("3分20秒",timing.duration())
        assertEquals(timing,after.update(done,json(),t+400000,true))
        assertFalse(saved!!.contains("vase"))
        assertEquals(timing,session().update(done,json(),t+500000,false))
        assertEquals(2,writes)
        assertNull(session().update(done.copy(name="part"),json(),t+501000,false).end)
        assertEquals(PrintTiming(t+600000),after.update(run,json(),t+600000,true))
        assertEquals("10秒",after.update(done,json(),t+610000,true).duration())
    }
    @Test fun neverUseConnectTimeAsCompletion(){
        val done=Report("FINISH","part",100,0)
        val tracker=PrintTracker(null,t){}
        val missing=json("gcode_start_time" to "0","gcode_end_time" to t+5000)
        assertEquals(PrintTiming(),tracker.update(done,missing,t,false))
        assertEquals(PrintTiming(),tracker.update(done,json(),t+5000,true))
        val mid=PrintTracker(null,t){}
        mid.update(done.copy(state="RUNNING",progress=90),json(),t,false)
        assertEquals(PrintTiming(end=t+55000),mid.update(done,json(),t+55000,true))
        val lost=PrintTracker(null,t){}
        lost.update(done.copy(state="RUNNING"),json("gcode_start_time" to "1800000000"),t,false)
        assertEquals(PrintTiming(t),lost.update(done,json(),t+100000,false))
    }
    @Test fun printerTimestampsAndDates(){
        val tracker=PrintTracker("bad data",t){}
        val done=Report("FINISH","part")
        val stamp=json("gcode_start_time" to "1800000000","gcode_end_time" to t+90000000)
        assertEquals("25小时0分",tracker.update(done,stamp,t+91000000,false).duration())
        val zone=java.time.ZoneOffset.UTC
        val day=java.time.LocalDate.of(2026,12,18)
        val end=day.atTime(23,51).toInstant(zone).toEpochMilli()
        assertEquals("23:51",printTime(end,false,zone,day))
        assertEquals("昨天 23:51",printTime(end,false,zone,day.plusDays(1)))
        assertEquals("12-18 23:51",printTime(end,false,zone,day.plusDays(2)))
    }
    @Test fun lateStartStampSurvivesReconnect(){
        var saved:String?=null
        val tracker=PrintTracker(null,t){saved=it}
        val run=Report("RUNNING","part")
        val done=run.copy(state="FINISH")
        val stale=json("gcode_start_time" to t-800000)
        tracker.update(done,stale,t,false)
        tracker.update(run.copy(state="PREPARE"),stale,t+1000,true)
        assertEquals(t+1000,tracker.update(run,stale,t+2000,true).start)
        val current=json("gcode_start_time" to t+3000,"subtask_id" to "42")
        tracker.update(run,current,t+5000,true)
        val result=tracker.update(done,json(),t+103000,true)
        assertEquals("1分40秒",result.duration())
        assertEquals(result,PrintTracker(saved,t+500000){}.update(done,current,t+500000,false))
        val partial=PrintTracker(saved,t+500000){}
        assertEquals(result,partial.update(done,json(),t+500000,false))
        current.put("subtask_id","43")
        assertNull(partial.update(done,current,t+500000,true).end)
        assertNull(PrintTracker(saved,t+500000){}.update(done,current,t+500000,false).end)
    }
    @Test fun abortAndNewTask(){
        var saved:String?=null
        val tracker=PrintTracker(null,t){saved=it}
        val run=Report("RUNNING","part")
        tracker.update(run,json("gcode_start_time" to t),t,false)
        val done=run.copy(state="FINISH")
        tracker.update(done,json(),t+20000,true)
        val next=PrintTracker(saved,t+50000){saved=it}
        assertEquals(PrintTiming(t+30000),next.update(done,json("gcode_start_time" to t+30000),t+50000,false))
        next.update(run,json(),t+60000,true)
        assertEquals(PrintTiming(),next.update(run.copy(state="FAILED"),json(),t+70000,true))
        assertNull(saved)
    }
    private val ready=Report(kind=PrinterKind.P1S,state="FINISH",nozzle=222.0,homeBits=7,amsState=768,tray=0,
        slots=listOf(Spool(0,"PLA","FE4321",90,190,230),Spool(5,"PETG","112233",48,230,260)))
    private fun encode(action:Manual,r:Report=ready)=JSONObject(action.packet(r,"7")).getJSONObject("print")
    @Test fun chamberFeedback(){
        val off=Link(ready.copy(light=false),true)
        assertNull(off.copy(online=false).startLamp(true))
        assertNull(off.startLamp(false))
        val locked=checkNotNull(off.startLamp(true))
        assertEquals(true,locked.lamp.displayed)
        assertFalse(locked.lamp.canToggle)
        assertNull(locked.startLamp(true))
        assertNull(locked.startLamp(false))
        val sent=locked.copy(lampRequest=locked.lampRequest!!.copy(sentAt=500))
        val stale=sent.receive(off.report,false,400)
        assertTrue(stale.lamp.busy)
        val temp=json("bed_temper" to 55)
        val partial=sent.receive(off.report.merge(temp),temp.chamberLight(),7200)
        assertTrue(partial.lamp.busy)
        assertEquals(true,partial.lamp.displayed)
        val other=json("lights_report" to JSONArray().put(json("node" to "work_light","mode" to "on")))
        assertNull(other.chamberLight())
        val echo=json("lights_report" to JSONArray().put(json("node" to "chamber_light","mode" to "on")))
        val on=partial.receive(partial.report.merge(echo),echo.chamberLight(),7300)
        assertTrue(on.lamp.canToggle)
        assertEquals(true,on.lamp.displayed)
        val waiting=on.startLamp(false)!!
        assertEquals(false,waiting.lamp.displayed)
        val unresolved=waiting.copy(lampRequest=LampRequest(false,7500,13500))
        assertFalse(unresolved.lamp.canToggle)
        assertEquals(false,unresolved.lamp.displayed)
        assertFalse(unresolved.receive(on.report,true,13499).lamp.canToggle)
        assertFalse(unresolved.receive(on.report,null,17000).lamp.canToggle)
        val rejected=unresolved.receive(on.report,true,17000)
        assertTrue(rejected.lamp.canToggle)
        assertEquals(true,rejected.lamp.displayed)
        val late=unresolved.receive(off.report,false,17000)
        assertTrue(late.lamp.canToggle)
        assertEquals(false,late.lamp.displayed)
    }
    @Test fun staleChamberSnapshotsDoNotBounceTheSwitch(){
        for(initial in listOf(true,false)){
            val old=ready.copy(light=initial)
            val target=old.copy(light=!initial)
            var link=Link(old,true).startLamp(!initial)!!.copy(lampRequest=LampRequest(!initial,500))
            assertTrue(link.receive(target,!initial,499).lamp.busy)
            assertTrue(link.receive(target,!initial,500).lamp.canToggle)
            for(at in listOf(501L,1500L,2000L,4900L,6499L)){
                link=link.receive(old,initial,at)
                assertEquals(!initial,link.lamp.displayed)
                assertFalse(link.lamp.canToggle)
                assertNull(link.startLamp(initial))
            }
            val confirmed=link.receive(target,!initial,6500)
            assertEquals(!initial,confirmed.lamp.displayed)
            assertTrue(confirmed.lamp.canToggle)
            assertEquals(initial,confirmed.receive(old,initial,9000).lamp.displayed)
        }
    }
    @Test fun switchFeedback(){
        for(initial in listOf(false,true)){
            val saved=Reading(initial)
            val changing=saved.begin(!initial)!!
            assertEquals(!initial,changing.displayed)
            assertEquals(initial,changing.on)
            assertFalse(changing.canToggle)
            assertNull(changing.begin(initial))
            assertNull(changing.begin(null))
            val lost=changing.failed("timeout")
            assertEquals(initial,lost.displayed)
            assertFalse(lost.canToggle)
            assertNull(lost.begin(!initial))
            assertNotNull(lost.begin(null))
            assertTrue(Reading(!initial).canToggle)
            assertEquals(initial,saved.begin(null)!!.displayed)
        }
        val mi=fan.copy(route=Route.MI)
        assertEquals(2,cloudRequest(mi,null,true).getInt("datasource"))
        assertFalse(cloudRequest(mi,true,true).has("datasource"))
        assertFalse(cloudRequest(mi,null,false).has("datasource"))
    }
    @Test fun homingFlags(){
        val signed=ready.merge(json("home_flag" to -2147483641))
        assertEquals(7,signed.homeBits)
        assertEquals("XYZ 已回零",signed.axisStatus)
        val unsigned=ready.merge(json("home_flag" to "2147483655"))
        assertEquals(signed.homeFlag,unsigned.homeFlag)
        val none=ready.merge(json("home_flag" to 0)).merge(json("bed_temper" to 24))
        val partial=none.merge(json("home_flag" to 0x803))
        assertEquals("Z 未回零",partial.axisStatus)
        assertTrue(none.noAxisFeedback)
        assertFalse(partial.noAxisFeedback)
        for(axis in "XYZ"){
            assertNull(Manual.Move(axis,1).blocked(signed))
            assertNotNull(Manual.Move(axis,1).blocked(none))
            val confirmed=Manual.Move(axis,1,true)
            assertNull(confirmed.blocked(none))
            assertNotNull(confirmed.blocked(none.copy(state="RUNNING")))
            assertNotNull(confirmed.blocked(none.merge(json("home_flag" to 0x800))))
            assertNotNull(confirmed.blocked(none.merge(json("home_flag" to "invalid"))))
            assertEquals(axis=='Z',confirmed.blocked(partial)!=null)
        }
    }
    @Test fun fanFeedback(){
        val packed=json("fan_gear" to 0x80ff00,"cooling_fan_speed" to "15")
        val initial=ready.merge(packed)
        assertEquals(listOf(0,100,50),initial.fans)
        val request=FanRequest(50,100)
        val other=FanRequest(0,110)
        var link=Link(initial,true).setFan(0,null,request).setFan(1,null,other)
        assertEquals(50,link.shownFan(0))
        assertEquals(0,link.shownFan(1))
        assertSame(request,link.setFan(0,null,other).fanRequests[0])
        fun update(p:JSONObject,t:Long){
            link=link.receive(link.report.merge(p),null,t,p.fanReadings())
        }
        update(json("cooling_fan_speed" to "8"),99)
        update(json("cooling_fan_speed" to "0"),2000)
        update(json("big_fan2_speed" to 8),2500)
        assertEquals(50,link.shownFan(0))
        assertEquals(2,link.fanRequests.size)
        update(json("cooling_fan_speed" to 8),3000)
        assertEquals(53,link.shownFan(0))
        assertEquals(setOf(1),link.fanRequests.keys)
        link=link.setFan(1,other,other.copy(verifyAt=6200))
        update(packed,6100)
        update(json("bed_temper" to 25),6300)
        assertEquals(0,link.shownFan(1))
        update(packed,6600)
        assertEquals(100,link.shownFan(1))
        assertTrue(link.fanRequests.isEmpty())
        assertEquals(0,link.setFan(0,null,request).setFan(0,request,null).shownFan(0))
    }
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
    @Test fun progressiveListing()=kotlinx.coroutines.runBlocking{
        val source=buildString{
            append("total 5000\r\n")
            for(i in 1..5000)append("-rw-r--r-- 1 root root 1234 Jan 01 12:30 文件$i.3mf\r\n")
            append("-rw-r--r-- 1 root root 1234 Jan 01 12:30 文件1.3mf\r\n")
            append("-rw-r--r-- 1 root root 1234 Jan 01 12:30 ../unsafe.gcode\r\n")
            append("-rw-r--r-- 1 root root 1234 Jan 01 12:30 ignore.mp4\n")
            append("type=file;size=25;modify=20260401010000; 最后一件.gcode")
        }.toByteArray()
        val packets=object:java.io.ByteArrayInputStream(source){
            override fun read(bytes:ByteArray,off:Int,len:Int)=super.read(bytes,off,minOf(len,7))
        }
        val batches=mutableListOf<List<CardItem>>()
        val all=Listing.read("/cache",CardInput(packets,source.size.toLong())){visible->
            if(batches.isEmpty())assertTrue(packets.available()>source.size/2)
            batches.add(visible)
        }
        assertEquals("/cache/文件1.3mf",batches.first().single().path)
        assertTrue(batches.any{it.size==8})
        assertEquals(5001,all.size)
        assertEquals("最后一件.gcode",all.last().name)
        assertEquals(all,batches.last())
        for((a,b) in batches.zipWithNext()){
            assertTrue(a.size<b.size)
            assertEquals(a,b.take(a.size))
        }
        val sorted=DirectorySnapshot.complete(all,java.time.LocalDate.of(2026,5,1))
        assertEquals(5001,sorted.fileCount)
        assertEquals(all.last(),sorted.rows(true).first())
        assertEquals(all.first(),sorted.rows(false).first())
    }

    @Test fun directoryFailures()=kotlinx.coroutines.runBlocking{
        val row="type=file;size=123; part.3mf\r\n"
        val source=(row+row).byteInputStream()
        assertTrue(runCatching{Listing.read("/",CardInput(source,row.length.toLong()))}.exceptionOrNull() is DeviceError)
        assertTrue(runCatching{Listing.read("/","nonsense".byteInputStream())}.exceptionOrNull() is DeviceError)
        assertTrue(Listing.read("/","total 0\n".byteInputStream()).isEmpty())
        var partial=0
        val stopped=runCatching{
            Listing.read("/",(row.repeat(100)).byteInputStream()){
                partial++
                throw kotlinx.coroutines.CancellationException("left directory")
            }
        }
        assertTrue(stopped.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertEquals(1,partial)
    }

    @Test fun directoryCacheScope(){
        val cache=DirectoryCache()
        val p=Printer(serial="printer-a")
        val q=p.copy(serial="printer-b")
        val files=listOf(CardItem("/cache/test.3mf",false,123))
        val page=DirectorySnapshot.complete(files,java.time.LocalDate.of(2026,3,2))
        cache.put(p,"/cache",page)
        assertNull(cache.get(q,"/cache"))
        assertNull(cache.get(p,"/"))
        assertTrue(runCatching{cache.put(p,"/cache",DirectorySnapshot.partial(files))}.isFailure)
        assertSame(page,cache.get(p,"/cache"))
        repeat(8){cache.put(p,"/dir$it",page)}
        assertNull(cache.get(p,"/cache"))
        cache.put(q,"/cache",page)
        assertNull(cache.get(p,"/dir7"))
        cache.clear()
        assertNull(cache.get(q,"/cache"))
    }

    @Test fun cardAccessByModel(){
        val p=Printer("192.168.1.23","01P00A123456789","12345678")
        p.requireCard(true)
        assertTrue(p.canStartFile)
        for((prefix,id,title) in listOf(Triple("039","N2S","A1"),Triple("030","N1","A1 mini"))){
            val a=p.copy(serial=prefix+"00A123456789")
            val found=FoundPrinter(a.ip,a.serial,"工作台",id)
            assertEquals(title,found.modelName)
            assertEquals(title,found.copy(sn="").modelName)
            assertEquals(title,found.copy(model="").modelName)
            assertEquals(a.kind,found.kind)
            a.requireCard(true)
            assertTrue(found.compatible)
            assertTrue(a.canStartFile)
            assertThrows(DeviceError::class.java){a.requireCard(false)}
            assertThrows(DeviceError::class.java){a.copy(code="").requireCard(true)}
        }
        for(prefix in listOf("331","32X","999")){
            val other=p.copy(serial=prefix+"00A123456789")
            other.requireCard(true)
            assertTrue(other.canStartFile)
            assertThrows(DeviceError::class.java){other.requireCard(false)}
            assertThrows(DeviceError::class.java){other.copy(code="").requireCard(true)}
        }
    }

    @Test fun rackCommandAddressesAndPrintGuards(){
        for(layout in Rack.entries){
            val last=layout.base+layout.count-1
            val spool=Spool(last,"PLA","FFAA00",low=190,high=230)
            val r=ready.copy(kind=null,rack=layout,tray=255,slots=listOf(spool),trayMask=0,connectionId=7)
                .merge(json("gcode_state" to "IDLE"))
            assertEquals(7,r.connectionId)
            assertEquals("G28\n",encode(Manual.Home,r).getString("param"))
            val load=encode(r.change(last),r)
            assertEquals(layout.unit,load.getInt("ams_id"))
            assertEquals(layout.unit,load.getInt("target"))
            assertEquals(layout.count-1,load.getInt("slot_id"))
            val loaded=r.copy(tray=last)
            val unload=encode(loaded.change(255),loaded)
            assertEquals(255,unload.getInt("target"))
            assertEquals(256-layout.count,unload.getInt("slot_id"))
            assertEquals(0,unload.getInt("extruder_id"))
            assertEquals(210,unload.getInt("tar_temp"))
            assertNotNull(loaded.change(255).blocked(loaded.copy(state="RUNNING")))
            assertNotNull(Manual.Move('Z',1).blocked(loaded.copy(homeBits=0)))
            assertNotNull(Manual.Feed(1,last).blocked(loaded.copy(nozzle=30.0)))
            val plate=Plate(1,listOf(Material(1,"PLA","FFAA00")),1,"Bambu Lab "+layout.model)
            val plan=PrintPlan(CardItem("/cache/a.3mf",false,500),plate,true,mapOf(1 to spool))
            val job=JSONObject(plan.packet(r,"9")).getJSONObject("print")
            assertEquals(last,job.getJSONArray("ams_mapping").getInt(0))
            val pair=job.getJSONArray("ams_mapping2").getJSONObject(0)
            assertEquals(layout.unit,pair.getInt("ams_id"))
            assertEquals(layout.count-1,pair.getInt("slot_id"))
            assertNotNull(plan.copy(plate=plate.copy(model="A1")).blocked(r))
            assertNotNull(plan.blocked(r.copy(state="RUNNING")))
        }
    }

    @Test fun aSeriesPrintAndFilamentMapping(){
        for(kind in PrinterKind.entries){
            val r=ready.copy(kind=kind).merge(json("gcode_state" to "IDLE","home_flag" to 7))
            assertEquals(kind,r.kind)
            val slot=r.slots.first()
            val plan=PrintPlan(CardItem("/支架.gcode.3mf",false,1000),
                Plate(2,listOf(Material(1,"PLA",slot.color)),1,"Bambu Lab "+kind.title),true,mapOf(1 to slot))
            val job=JSONObject(plan.packet(r,"7")).getJSONObject("print")
            assertEquals("project_file",job.getString("command"))
            assertEquals("file:///sdcard/支架.gcode.3mf",job.getString("url"))
            assertEquals("Metadata/plate_2.gcode",job.getString("param"))
            assertEquals("[0]",job.getJSONArray("ams_mapping").toString())
            assertTrue(job.getBoolean("use_ams"))
            for(other in PrinterKind.entries){
                val matched=other==kind
                assertEquals(matched,plan.plate.matches(other))
                assertEquals(matched,plan.plate.copy(model=other.modelId).matches(kind))
                assertEquals(matched,runCatching{plan.packet(r.copy(kind=other),"7")}.isSuccess)
            }
            val raw=PrintPlan(CardItem("/cache/raw.gcode",false,1000),Plate(0),false,emptyMap())
            assertEquals("/sdcard/cache/raw.gcode",JSONObject(raw.packet(r,"8")).getJSONObject("print").getString("param"))
            assertNotNull(plan.blocked(r.copy(state="RUNNING")))
        }
    }

    @Test fun aSeriesControls(){
        assertEquals(-10,PrinterKind.P1S.zStep(true,10))
        for(kind in listOf(PrinterKind.A1,PrinterKind.A1_MINI)){
            val r=ready.copy(kind=kind).merge(json("chamber_temper" to 5,"home_flag" to 7))
            assertNull(r.chamberTemp)
            assertEquals("G28\n",encode(Manual.Home,r).getString("param"))
            val up=Manual.Move('Z',kind.zStep(true,10))
            assertEquals("喷头上升 1 mm",up.labelFor(kind))
            assertTrue("G1 Z1 F480" in encode(up,r).getString("param"))
            assertEquals(-10,kind.zStep(false,10))
            assertNotNull(up.blocked(r.copy(homeBits=3)))
            assertNotNull(up.blocked(r.copy(state="RUNNING")))
            assertEquals("M104 S215\n",encode(Manual.Heat(false,215),r).getString("param"))
            val max=if(kind==PrinterKind.A1)100 else 80
            assertEquals("M140 S$max\n",encode(Manual.Heat(true,max),r).getString("param"))
            assertEquals(kind==PrinterKind.A1,runCatching{encode(Manual.Heat(true,90),r)}.isSuccess)
            assertEquals("M106 P1 S128\n",encode(Manual.Fan(1,50),r).getString("param"))
            assertNotNull(Manual.Fan(2,100).blocked(r))
            assertNotNull(Manual.Fan(3,100).blocked(r))
            assertTrue("G1 E5" in encode(Manual.Feed(5,0),r).getString("param"))
            assertNotNull(Manual.Feed(5,0).blocked(r.copy(nozzle=30.0)))
            assertEquals(255,encode(r.change(255),r).getInt("target"))
            val empty=r.copy(tray=255)
            assertEquals(0,encode(empty.change(0),empty).getInt("slot_id"))
        }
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
                entry("slice_info.config","""<config><plate><metadata key="index" value="4"/><filament id="2" type="PETG" color="#AABBCC" used_g="82.51"/></plate></config>""")
                entry("project_settings.config","""{"printer_model":"Bambu Lab P1S","filament_type":["PLA","PETG","PLA"]}""")
            }
            val parsed=Slices.read(f)
            assertEquals(listOf(2,4),parsed.map{it.number})
            assertEquals("AABBCC",parsed.last().materials.single().color)
            assertEquals(82.51,parsed.last().materials.single().grams)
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
            for(bad in listOf("RUNNING","PAUSE","PREPARE","","UNKNOWN"))
                assertTrue(runCatching{encode(m,ready.copy(state=bad))}.isFailure)
            assertNotNull(m.blocked(ready.copy(error=1)))
            assertNotNull(m.blocked(ready.copy(amsState=260)))
        }
        assertNull(Link(ready,true,at=1000).controlBlock(9000))
        assertNotNull(Link(ready,false,at=1000).controlBlock(1000))
        assertNotNull(Link(ready,true,at=1000).controlBlock(14000))
    }
    @Test fun failedPrintRecovery(){
        val failed=ready.copy(state="RUNNING").merge(json("gcode_state" to "FAILED","print_error" to 0))
        val cancelled=failed.merge(json("print_error" to 50348044))
        assertEquals("打印失败",failed.status)
        assertEquals("已取消",cancelled.status)
        assertFalse(cancelled.hasPrintFault)
        assertTrue(failed.copy(error=0x0300400D).hasPrintFault)
        val recovery=listOf(Manual.Heat(false,210),Manual.Heat(false,0),Manual.Home)+
            "XYZ".map{Manual.Move(it,10)}
        for(r in listOf(failed,cancelled)){
            assertEquals("FAILED",r.state)
            assertNull(r.recoveryBlock)
            assertEquals("M104 S210\n",encode(Manual.Heat(false,210),r).getString("param"))
            for(action in recovery){
                assertNull(action.blocked(r))
                assertEquals(encode(action,ready).getString("param"),encode(action,r).getString("param"))
                for(unsafe in listOf(r.copy(error=1),r.copy(error=0x0300400D),r.copy(amsState=260),
                    r.copy(state="PREPARE"),r.copy(state="RUNNING"),r.copy(state="PAUSE"))){
                    assertTrue(runCatching{encode(action,unsafe)}.isFailure)
                }
            }
            assertNotNull(Manual.Move('Z',10).blocked(r.copy(homeBits=3)))
            assertNotNull(Manual.Move('X',10,true).blocked(r.copy(homeBits=null)))
            assertNotNull(Manual.Move('X',10).blocked(r.copy(homeBits=0,homeFlag=0L)))
            assertNotNull(Link(r,true,at=1000).controlBlock(1200))
            assertNull(r.manualBlock)
            assertNotNull(PrintPlan(CardItem("/a.gcode",false,90),Plate(0),false,emptyMap()).blocked(r))
        }
        assertNotNull(Manual.Home.blocked(cancelled.copy(state="IDLE")))
    }
    @Test fun stoppedDeviceControlsMatchIdle(){
        for(kind in PrinterKind.entries){
            val idle=ready.copy(kind=kind,state="IDLE")
            val actions=listOf(Manual.Feed(5,0),Manual.Feed(-5,0),Manual.Heat(true,55),Manual.Heat(true,0))+
                (1..kind.fanCount).flatMap{listOf(Manual.Fan(it,0),Manual.Fan(it,60))}
            for(stopped in listOf(idle.copy(state="FAILED"),idle.copy(state="FAILED",error=0x0300400C),
                idle.copy(state="CANCELED"),idle.copy(state="CANCELLED"))){
                assertNull(stopped.manualBlock)
                for(action in actions){
                    assertNull(action.blocked(stopped))
                    assertEquals(action.packet(idle,"42"),action.packet(stopped,"42"))
                    for(bad in listOf(stopped.copy(error=1),stopped.copy(error=0x07008003),
                        stopped.copy(amsState=260),stopped.copy(state="PREPARE"),stopped.copy(state=""))){
                        assertNotNull(action.blocked(bad))
                        assertTrue(runCatching{action.packet(bad,"42",confirmedUnloadFault=true)}.isFailure)
                    }
                }
                for(length in listOf(-5,5)){
                    val feed=Manual.Feed(length,0)
                    assertNotNull(feed.blocked(stopped.copy(nozzle=28.0)))
                    assertNotNull(feed.blocked(stopped.copy(nozzle=235.0)))
                    assertNotNull(feed.blocked(stopped.copy(tray=2)))
                    assertNotNull(feed.blocked(stopped.copy(state="PAUSE")))
                }
                assertNotNull(Manual.Heat(true,0).blocked(stopped.copy(state="RUNNING")))
            }
        }
    }
    @Test fun unloadAfterStoppedPrint(){
        for(kind in PrinterKind.entries)for(error in listOf(0L,0x0300400CL)){
            val r=ready.copy(kind=kind,state="RUNNING").merge(json("gcode_state" to "FAILED","print_error" to error))
            val unload=r.change(255)
            assertNull(unload.blocked(r))
            assertEquals("确认退料",unload.confirmLabel)
            assertEquals(unload.packet(ready,"7"),unload.packet(r,"7"))
            val command=encode(unload,r)
            assertEquals("ams_change_filament",command.getString("command"))
            assertEquals(255,command.getInt("target"))
            assertEquals(255,command.getInt("slot_id"))
            assertEquals(0,command.getInt("ams_id"))
            assertNull(r.change(5).blocked(r))
            for(bad in listOf(r.copy(tray=5),r.copy(amsState=260),r.copy(amsState=null),
                r.copy(error=0x07008003),r.copy(error=0x07008004),r.copy(error=1),
                r.copy(slots=emptyList()),r.copy(state="PAUSE",error=0),r.copy(state="RUNNING",error=0),
                r.copy(state="PREPARE",error=0))){
                assertNotNull(unload.blocked(bad))
                assertTrue(runCatching{unload.packet(bad,"7",confirmedUnloadFault=true)}.isFailure)
            }
            for(tray in listOf(null,254,255)){
                val bad=r.copy(tray=tray)
                assertNotNull(bad.change(255).blocked(bad))
            }
        }
    }
    @Test fun reloadAfterStoppedPrint(){
        for(kind in PrinterKind.entries)for(error in listOf(0L,0x0300400CL)){
            val next=Spool(2,"PETG","112233",48,230,260)
            val stopped=ready.copy(kind=kind,state="FAILED",error=error,slots=listOf(ready.slots.first(),next))
            val busy=stopped.merge(json("ams_status" to 260))
            val unloaded=busy.merge(json("ams_status" to 0,"ams" to json("tray_now" to "255")))
            assertEquals(255,unloaded.tray)
            assertNull(unloaded.changeBlock)
            assertNotNull(unloaded.change(255).blocked(unloaded))
            val load=unloaded.change(2)
            assertEquals("确认进料",load.confirmLabel)
            assertEquals("ams_change_filament",encode(load,unloaded).getString("command"))
            assertEquals(2,encode(load,unloaded).getInt("target"))
            assertEquals(2,encode(load,unloaded).getInt("slot_id"))
            assertEquals(245,encode(load,unloaded).getInt("tar_temp"))
            assertEquals(2,encode(stopped.change(2),stopped).getInt("target"))
            assertNotNull(stopped.change(0).blocked(stopped))
            assertNotNull(stopped.change(2).blocked(unloaded))
            assertNotNull(load.blocked(unloaded.copy(slots=listOf(next.copy(color="FFFFFF")))))
            for(bad in listOf(busy,unloaded.copy(amsState=null),unloaded.copy(tray=null),unloaded.copy(tray=254),
                unloaded.copy(error=0x07008003),unloaded.copy(error=0x07008004),unloaded.copy(error=1),
                unloaded.copy(trayMask=1),unloaded.copy(slots=emptyList()),unloaded.copy(state="PAUSE",error=0),
                unloaded.copy(state="RUNNING",error=0),unloaded.copy(state="PREPARE",error=0))){
                assertTrue(runCatching{bad.change(2).packet(bad,"7",confirmedUnloadFault=true)}.isFailure)
            }
        }
    }
    @Test fun failedUnloadRequiresExplicitConfirmation(){
        val r=ready.merge(json("gcode_state" to "FAILED","print_error" to 0x07008003L))
        assertTrue(r.hasPrintFault && r.failedUnload)
        for(a in listOf(Manual.Home,Manual.Heat(false,215),Manual.Heat(false,0))+"XYZ".map{Manual.Move(it,10)}){
            assertNull(a.blocked(r))
            assertTrue(runCatching{a.packet(r,"3")}.isFailure)
            assertEquals(a.packet(ready,"3"),a.packet(r,"3",confirmedUnloadFault=true))
            for(v in listOf(r.copy(state="RUNNING"),r.copy(state="PAUSE"),r.copy(state="IDLE"),
                r.copy(error=0x07008004),r.copy(amsState=null),r.copy(amsState=260))){
                assertTrue(runCatching{a.packet(v,"3",confirmedUnloadFault=true)}.isFailure)
            }
        }
        assertNotNull(Manual.Move('Z',1).blocked(r.copy(homeBits=3)))
        assertNotNull(Manual.Feed(1,0).blocked(r))
        assertNotNull(r.change(255).blocked(r))
        assertNotNull(r.manualBlock)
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
    @Test fun enclosureAndAmsTemperatures(){
        val update=JSONObject("""{"chamber_temper":38.4,"ams":{"tray_now":"4","ams":[
            {"id":"0","temp":"25.7"},{"id":"1","temp":30,"humidity_raw":"37"}]}}""")
        val report=Report().merge(update)
        assertEquals(38.4,report.chamberTemp)
        assertEquals(mapOf(0 to 25.7,1 to 30.0),report.amsTemps)
        assertEquals(1,report.activeAms)
        val next=report.merge(JSONObject("""{"ams":{"ams":[{"id":"0","humidity":"2"}]}}"""))
        assertEquals(report.amsTemps,next.amsTemps)
        assertEquals(report.chamberTemp,next.chamberTemp)
        val removed=next.merge(JSONObject("""{"ams":{"tray_now":"255","ams_exist_bits":"02"}}"""))
        assertEquals(listOf(1),removed.amsUnits)
        assertEquals(1,removed.activeAms)
        assertTrue(removed.merge(JSONObject("""{"ams":{"ams":[]}}""")).amsTemps.isEmpty())
        val bad=next.merge(JSONObject("""{"chamber_temper":0,"ams":{"ams":[
            {"id":"0","temp":"NaN"},{"id":"1","temp":"0.0"},{"id":"5","temp":"50"}]}}"""))
        assertNull(bad.chamberTemp)
        assertTrue(bad.amsTemps.isEmpty())
        assertNull(next.merge(json("chamber_temper" to 5),p1s=true).chamberTemp)
        assertEquals(5.0,next.merge(json("chamber_temper" to 5)).chamberTemp)
        val packed=json("device" to json("ctc" to json("info" to json("temp" to ((60 shl 16)+43)))))
        assertEquals(43.0,next.merge(packed).chamberTemp)
    }
    @Test fun humidityPerAms(){
        val start=Report().merge(JSONObject("""{"ams":{"ams":[
            {"id":"0","humidity_raw":"32","humidity":"2"},
            {"id":1,"humidity":3},
            {"id":"2","humidity_raw":0,"humidity":0},
            {"id":"3","humidity_raw":"255","humidity":6}
        ]}}"""))
        assertEquals(setOf(0,1),start.amsHumidity.keys)
        assertEquals("湿度 32%",start.amsHumidity[0]?.label)
        assertEquals("湿度 3 级",start.amsHumidity[1]?.label)
        val change=start.merge(JSONObject("""{"ams":{"ams":[
            {"id":0,"tray":[{"id":0,"tray_type":"PLA"}]},
            {"id":1,"humidity_raw":48}
        ]}}""")).merge(json("mc_percent" to 65))
        assertEquals("湿度 32%",change.amsHumidity[0]?.label)
        assertEquals("湿度 48%",change.amsHumidity[1]?.label)
        val missing=change.merge(JSONObject("""{"ams":{"ams":[
            {"id":"0","humidity_raw":null},{"id":"1","humidity_raw":"-1","humidity":"?"}
        ]}}"""))
        assertEquals("湿度 2 级",missing.amsHumidity[0]?.label)
        assertNull(missing.amsHumidity[1])
        assertEquals(setOf(1),change.merge(json("ams" to json("ams_exist_bits" to "02"))).amsHumidity.keys)
        assertTrue(change.merge(json("ams" to json("ams" to JSONArray()))).amsHumidity.isEmpty())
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
    @Test fun screenDelaySettings(){
        assertEquals(listOf(5,30,60,300),ScreenDelay.entries.map { it.seconds })
        for(delay in ScreenDelay.entries){
            val cfg=Config(detect=true,lock=true,screenDelay=delay)
            assertEquals(cfg,Config.decode(cfg.encode()))
        }
        assertEquals(ScreenDelay.THIRTY_SECONDS,Config().screenDelay)
        assertEquals(ScreenDelay.THIRTY_SECONDS,Config.decode("{}").screenDelay)
        assertEquals(ScreenDelay.THIRTY_SECONDS,Config.decode("""{"screen_delay":-1}""").screenDelay)
    }
    @Test fun screenDelayRestartsOnFaceAndTouch(){
        for(delay in ScreenDelay.entries){
            val timer=PresenceTimer(1000)
            val ms=delay.seconds*1000L
            assertFalse(timer.screenDue(1000+ms-1,0,delay))
            assertTrue(timer.screenDue(1000+ms,0,delay))
            val faceTime=2000+ms
            timer.frame(faceTime,true)
            timer.frame(faceTime+ms-1,false)
            assertFalse(timer.screenDue(faceTime+ms-1,1000,delay))
            assertTrue(timer.screenDue(faceTime+ms,1000,delay))
            val touch=faceTime+2500
            assertFalse(timer.screenDue(touch+ms-1,touch,delay))
            assertTrue(timer.screenDue(touch+ms,touch,delay))
            timer.frame(touch+ms,true)
            assertFalse(timer.screenDue(touch+ms,touch,delay))
        }
    }
    @Test fun screenDelayChangesWithoutChangingFaceAutomation(){
        val timer=PresenceTimer(0)
        timer.frame(1000,true)
        assertEquals(true,timer.frame(6000,false))
        assertTrue(timer.screenDue(6000,0,ScreenDelay.FIVE_SECONDS))
        assertFalse(timer.screenDue(6000,0,ScreenDelay.FIVE_MINUTES))
        assertEquals(false,timer.frame(31000,false))
        assertFalse(timer.screenDue(31000,0,ScreenDelay.FIVE_MINUTES))
        assertTrue(timer.screenDue(301000,0,ScreenDelay.FIVE_MINUTES))
    }
    private fun mask(score:(Int,Int)->Float):ByteBuffer {
        val data=ByteBuffer.allocateDirect(128*128*4).order(ByteOrder.nativeOrder())
        for(y in 0..127)for(x in 0..127)data.putFloat(score(x,y))
        data.flip()
        return data
    }
    @Test fun personAtEdgeAndCloseUp(){
        val presence=PersonPresence()
        for(edge in listOf(mask{x,_->if(x<12) .92f else 0f},mask{_,y->if(y>=100) .95f else 0f},mask{_,_->1f})){
            assertEquals(true,presence.detect(edge,128,128,1000))
            assertEquals(0,edge.position())
        }
        assertEquals(false,presence.detect(mask{_,_->0f},128,128,1650))
    }
    @Test fun personRejectsNoiseAndConfirmsSmallOrPartialSubjects(){
        val presence=PersonPresence()
        val speckles=mask{x,y->if(x%8<4 && y%8<4)1f else 0f}
        val weak=mask{x,_->if(x<48).68f else .1f}
        val small=mask{x,y->if(x<12 && y<12).95f else 0f}
        assertEquals(false,presence.detect(speckles,128,128,0))
        assertEquals(false,presence.detect(speckles,128,128,650))
        assertEquals(false,presence.detect(small,128,128,1300))
        assertEquals(true,presence.detect(small,128,128,1950))
        assertEquals(false,presence.detect(weak,128,128,8000))
        assertEquals(true,presence.detect(weak,128,128,8650))
        assertEquals(false,presence.detect(speckles,128,128,9300))
        assertEquals(false,presence.detect(weak,128,128,9950))
    }
    @Test fun invalidMaskIsUnknown(){
        val presence=PersonPresence()
        assertNull(presence.detect(mask{_,_->Float.NaN},128,128,0))
        assertNull(presence.detect(ByteBuffer.allocate(4),128,128,0))
        assertNull(presence.detect(ByteBuffer.allocate(0),0,0,0))
    }
    @Test fun legacyLightRemainsBound(){
        val old="""{"devices":[{"key":"desk","name":"工作灯","route":"HA","id":"light.desk","rule":"FACE"}],"detect":true,"screen_delay":60}"""
        val cfg=Config.decode(old)
        assertEquals(Rule.PERSON,cfg.devices.single().rule)
        assertEquals(ScreenDelay.ONE_MINUTE,cfg.screenDelay)
        assertTrue(cfg.detect)
        assertEquals("FACE",JSONObject(cfg.encode()).getJSONArray("devices").getJSONObject(0).getString("rule"))
        assertEquals(cfg,Config.decode(cfg.encode()))
    }
    @Test fun presence(){
        val p=PresenceTimer(0)
        assertNull(p.frame(1000,false))
        assertEquals(true,p.frame(11500,true))
        assertEquals(true,p.frame(41499,false))
        assertEquals(false,p.frame(41500,false))
        assertEquals(true,p.frame(42000,true))
        val light=fan.copy(rule=Rule.PERSON)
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
        assertTrue(other.compatible)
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
