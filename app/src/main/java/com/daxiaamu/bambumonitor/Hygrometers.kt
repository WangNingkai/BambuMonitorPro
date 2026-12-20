package com.daxiaamu.bambumonitor

// Readable environment properties in released MIoT temperature-humidity-sensor
// instances (https://miot-spec.org/miot-spec-v2/instances?status=all).
internal data class Hygrometer(val service:Int,val temperature:Int,val humidity:Int)
internal val hygrometers=buildMap {
    fun add(service:Int,temp:Int,rh:Int,vararg models:String){
        val spec=Hygrometer(service,temp,rh)
        for(model in models)check(put(model,spec)==null)
    }
    add(2,1,2,
        "beem.sensor_ht.gst","bemfa.sensor_ht.dht11","bolian.sensor_ht.th",
        "bright.sensor_ht.humit","bull.sensor_ht.pid067","bymiot.sensor_ht.v1",
        "cgllc.clock.dove","cgllc.sensor_ht.cgm1","cgllc.sensor_ht.dk2",
        "cgllc.sensor_ht.g1","cgllc.sensor_ht.qpg1","cleargrass.sensor_ht.dk1",
        "coolki.sensor_ht.ui1770","coolki.sensor_ht.uid15","coolki.sensor_ht.uid181",
        "espush.sensor_ht.es03","fine.sensor_ht.th","guixin.sensor_ht.wsdu1",
        "hsmart.sensor_ht.hs2th","ihome.sensor_ht.esth","jrnet.sensor_ht.senws1",
        "jyx.sensor_ht.030201","lfsmt.sensor_ht.ls063wh","lumi.sensor_ht.erv1",
        "lumi.sensor_ht.gl02","lumi.sensor_ht.htv1","lumi.sensor_ht.v1",
        "lumi.weather.v1","miaomiaoce.clock.ht02","miaomiaoce.sensor_ht.h1",
        "miaomiaoce.sensor_ht.t1","miaomiaoce.sensor_ht.t2","milamp.sensor_ht.sensor",
        "rsh.sensor_ht.1","sxmiot.sensor_ht.th0001","tuya.sensor_ht.ths",
        "zhimai.sensor_ht.zm003","zinguo.sensor_ht.t5")
    add(2,2,1,
        "feibit.sensor_ht.fzb870","heiman.sensor_ht.hs2th","kongke.sensor_ht.humi",
        "kongke.sensor_ht.temp")
    add(2,1001,1002,
        "anseny.sensor_ht.0121b","anseny.sensor_ht.0311b","anseny.sensor_ht.0314b",
        "anseny.sensor_ht.cx0710","anseny.sensor_ht.cx920b","anymetre.sensor_ht.th7m",
        "deli.sensor_ht.523bt","hccy.sensor_ht.3bx321","hccy.sensor_ht.mikos",
        "linp.sensor_ht.ks2bb","loease.sensor_ht.t49bt","miaomiaoce.sensor_ht.a1",
        "miot.sensor_ht.xd7","mirsz.sensor_ht.ht02","ptkj.sensor_ht.e1mini",
        "ptkj.sensor_ht.t1","qjiang.sensor_ht.002","riters.sensor_ht.2351",
        "sixwgh.sensor_ht.v1","sixwgh.sensor_ht.wsdj01","trony.sensor_ht.lvws01",
        "vchon.sensor_ht.mbs16","vchon.sensor_ht.mbs17","vchon.sensor_ht.mbs20",
        "vchon.sensor_ht.mbs7","wiing.sensor_ht.wsd01","xiaomi.sensor_ht.mini",
        "xiaomi.sensor_ht.minigl","xiaomi.sensor_ht.o3","ym001.sensor_ht.ymwsdj",
        "yoda.sensor_ht.le508","yongsh.sensor_ht.kd30","yongsh.sensor_ht.st34",
        "yongsh.sensor_ht.st60","yongsh.sensor_ht.st70","yqll.sensor_ht.dm1095",
        "yutai.sensor_ht.wds02","yutai.sensor_ht.wsd01","zhiee.sensor_ht.wsdj01",
        "zipu.sensor_ht.cda05")
    add(2,1001,1008,
        "bull.sensor_ht.t01e1c","cgllc.sensor_ht.cgdk3","cgllc.sensor_ht.cgg3",
        "duka.sensor_ht.th2","hx888.sensor_ht.hxwb","line.sensor_ht.fth1",
        "line.sensor_ht.fth1s","line.sensor_ht.th1","line.sensor_ht.th1s",
        "linp.sensor_ht.ks1bp","mirsz.sensor_ht.te110","mirsz.sensor_ht.te500")
    add(2,1010,1002,
        "yg1.sensor_ht.sens02")
    add(3,1001,1002,
        "miaomiaoce.sensor_ht.o2","miaomiaoce.sensor_ht.t8","miaomiaoce.sensor_ht.t9")
    add(3,1001,1008,
        "miaomiaoce.sensor_ht.t4","miaomiaoce.sensor_ht.t6","tofan.sensor_ht.ht01")
    add(6,1001,1002,
        "lyhte3.sensor_ht.0001")
    add(7,1001,1002,
        "xiaomi.sensor_ht.3prog","xiaomi.sensor_ht.new3pr")
}
