package com.daxiaamu.bambumonitor

import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.json.JSONArray
import org.json.JSONObject

internal data class Material(val index:Int,val type:String,val color:String,val grams:Double?=null)
internal data class Plate(val number:Int,val materials:List<Material> = emptyList(),
    val slots:Int=0,val model:String="",val nozzle:String="",val seconds:Int=0,
    val thumb:ByteArray?=null,val md5:String=""){
    val entry get()="Metadata/plate_$number.gcode"
    fun matches(kind:PrinterKind):Boolean {
        if(model.isBlank())return true
        // A1 is a prefix of A1 mini. Compare complete identifiers after normalization.
        val id=model.trim().uppercase().removePrefix("BAMBU LAB ").replace(" ","")
        return id==kind.modelId || id==kind.title.uppercase().replace(" ","")
    }
}

internal object Slices {
    private val platePath=Regex("""Metadata/plate_([1-9]\d{0,2})\.gcode""")
    private fun Element.tags(name:String):List<Element>{
        val nodes=getElementsByTagName(name)
        return (0 until nodes.length).map{nodes.item(it) as Element}
    }
    fun read(file:File):List<Plate> = ZipFile(file).use{zip->
        if(zip.size()>20000)throw DeviceError("切片包含的文件过多")
        val plates=zip.entries().asSequence().filter{it.size>0}.mapNotNull{platePath.matchEntire(it.name)?.groupValues?.get(1)?.toInt()}.sorted().toList()
        if(plates.isEmpty())throw DeviceError("未找到已切片的打印盘，请先在电脑上切片")
        if(plates.size>64 || plates.distinct()!=plates)throw DeviceError("打印盘编号异常")
        fun part(path:String,limit:Int):ByteArray?{
            val e=zip.getEntry(path)?:return null
            if(e.size !in 1L..limit.toLong())return null
            return zip.getInputStream(e).use{stream->
                val data=ByteArray(e.size.toInt())
                java.io.DataInputStream(stream).readFully(data)
                data
            }
        }
        val info=part("Metadata/slice_info.config",2*1024*1024)?.toString(Charsets.UTF_8)
        val xml=info?.let{
            if(it.contains("<!DOCTYPE",true)||it.contains("<!ENTITY",true))throw DeviceError("不支持此切片配置")
            val builder=DocumentBuilderFactory.newInstance().apply{isExpandEntityReferences=false}.newDocumentBuilder()
            builder.setEntityResolver { _,_->throw org.xml.sax.SAXException("外部引用") }
            builder.parse(org.xml.sax.InputSource(it.reader())).documentElement.tags("plate")
        }.orEmpty()
        val settings=part("Metadata/project_settings.config",2*1024*1024)?.let{
            runCatching{JSONObject(it.toString(Charsets.UTF_8))}.getOrNull()
        }
        val count=settings?.optJSONArray("filament_type")?.length()?:0
        fun Element.props()=tags("metadata").associate{it.getAttribute("key") to it.getAttribute("value")}
        val byId=xml.associateBy{it.props()["index"]?.toIntOrNull()}
        var budget=8*1024*1024
        plates.map{n->
            val plate=byId[n]
            val props=plate?.props().orEmpty()
            val materials=plate?.tags("filament").orEmpty().map{f->
                val id=f.getAttribute("id").toIntOrNull()?.takeIf{it in 1..64}?:throw DeviceError("未知的耗材编号")
                Material(id,f.getAttribute("type").take(28),f.getAttribute("color").removePrefix("#").take(6),
                    f.getAttribute("used_g").toDoubleOrNull()?.takeIf{it>0 && it<=100000})
            }.distinctBy{it.index}.sortedBy{it.index}
            val thumb=part("Metadata/plate_$n.png",minOf(1024000,budget))?:
                part("Metadata/plate_${n}_small.png",minOf(512000,budget))
            budget-=thumb?.size?:0
            val md5=part("Metadata/plate_$n.gcode.md5",96)?.toString(Charsets.US_ASCII)?.trim()
                ?.takeIf{it.matches(Regex("[A-Fa-f0-9]{32}"))}.orEmpty()
            val model=settings?.optString("printer_model")?.takeIf{it.isNotBlank()}?:props["printer_model_id"].orEmpty()
            Plate(n,materials,maxOf(count,materials.lastOrNull()?.index?:0),model.take(50),
                props["nozzle_diameters"].orEmpty().take(15),props["prediction"]?.toIntOrNull()?:0,thumb,md5)
        }
    }
}

internal data class PrintPlan(val item:CardItem,val plate:Plate,val ams:Boolean,val mapping:Map<Int,Spool>,
    val level:Boolean=true,val timelapse:Boolean=false){
    fun blocked(r:Report,original:ReprintKey?=null):String? {
        if(original!=null && original!=r.reprintKey())return "任务已变化，请重新打开"
        val blocked=if(original==null)r.idleBlock else r.manualBlock
        blocked?.let{return it}
        val kind=r.kind
        if(!Listing.safe(item.path)|| !item.printable || item.size==0L)return "文件无效"
        if(item.raw)return if(plate.number!=0 || ams)"G-code 使用文件内的指令" else null
        val id=plate.model.trim().uppercase().removePrefix("BAMBU LAB ").replace(" ","")
        val matches=when{
            r.rack!=null -> id.isEmpty() || id==r.rack.model || id==if(r.rack==Rack.P3C)"N11" else "N10"
            kind!=null -> plate.matches(kind)
            else -> id.isEmpty()
        }
        if(plate.number !in 1..999 || !matches)return "请使用为 ${r.modelTitle} 切片的文件"
        if(!ams)return if(plate.materials.size>1)"多色任务需要配置 AMS" else null
        if(plate.slots !in 1..64 || plate.materials.isEmpty())return "缺少 AMS 耗材信息"
        if(r.amsState==null)return "等待 AMS 上报"
        for(m in plate.materials){
            val slot=mapping[m.index]?:return "请选择耗材 ${m.index} 的料槽"
            if(m.index !in 1..plate.slots || !r.present(slot.number))return "所选料槽不可用"
            val live=r.slots.first{it.number==slot.number}
            if(slot.type!=live.type || slot.color!=live.color)return "料槽已变化，请重新选择"
            if(m.type.isNotBlank() && !slot.type.equals(m.type,true))return "料槽与切片材料不符"
        }
        return null
    }
    fun packet(r:Report,sequence:String,original:ReprintKey?=null):String{
        check(blocked(r,original)==null)
        val p=json("sequence_id" to sequence)
        if(item.raw){
            p.put("command","gcode_file").put("param","/sdcard"+item.path)
        }else{
            val ids=if(ams)List(plate.slots){ i->if(plate.materials.any{it.index==i+1})mapping.getValue(i+1).number else -1} else listOf(-1)
            val url=when{
                item.internalStorage -> "brtc://emmc/"+item.name
                r.rack!=null -> "ftp://"+item.path.removePrefix("/")
                else -> "file:///sdcard"+item.path
            }
            val flat=ids.map{if(it in 24..27)slotIndex(it) else it}
            p.put("command","project_file").put("param",plate.entry).put("url",url)
                .put("subtask_name",item.name.substringBeforeLast('.').removeSuffix(".gcode"))
                .put("project_id","0").put("profile_id","0").put("task_id","0").put("subtask_id","0")
                .put("bed_type","auto").put("bed_leveling",level).put("timelapse",timelapse)
                .put("flow_cali",false).put("vibration_cali",false).put("layer_inspect",false)
                .put("use_ams",ams).put("ams_mapping",JSONArray(flat)).put("md5",plate.md5)
            if(ams && (r.rack!=null || ids.any{it>15}))p.put("ams_mapping2",JSONArray(ids.map{
                json("ams_id" to (slotUnit(it) ?: 255),"slot_id" to if(it<0)255 else slotIndex(it))
            }))
        }
        return json("print" to p).toString()
    }
}
