package com.daxiaamu.bambumonitor

import java.time.LocalDate
import java.time.LocalDateTime

// The wire order is append-only during a scan. Build the two final orderings
// once on a worker, never from a scrolling or recomposing LazyColumn.
internal class DirectorySnapshot private constructor(
    private val latest:List<CardItem>,private val names:List<CardItem>,val complete:Boolean
){
    val fileCount=latest.count{!it.folder}
    val pathLength=if(complete)latest.sumOf{it.path.length} else 0
    val size get()=latest.size
    fun rows(recent:Boolean)=if(recent)latest else names

    private class Key(val item:CardItem,today:LocalDate){
        val name=item.name.lowercase()
        val group=when{!item.folder->2;name=="cache"->0;else->1}
        val date:LocalDateTime?=item.fileDate(today)
    }
    companion object{
        fun partial(batch:List<CardItem>)=DirectorySnapshot(batch,batch,false)
        fun complete(all:List<CardItem>,today:LocalDate):DirectorySnapshot{
            val index=all.map{Key(it,today)}
            val byType=compareBy<Key>{it.group}
            val names=index.sortedWith(byType.thenBy{it.name}).map{it.item}
            val latest=index.sortedWith(byType.thenByDescending{it.date}.thenBy{it.name}).map{it.item}
            return DirectorySnapshot(latest,names,true)
        }
    }
}

// UI-only LRU. File downloads and pre-print checks always go to the printer.
// Limit both entries and path characters. Never cache a partial or failed LIST.
internal class DirectoryCache{
    private val pages=LinkedHashMap<String,DirectorySnapshot>(8,.75f,true)
    private var owner:Printer?=null
    @Synchronized fun get(printer:Printer,dir:String)=if(printer==owner)pages[dir] else null
    @Synchronized fun clear(){owner=null;pages.clear()}
    @Synchronized fun put(printer:Printer,dir:String,page:DirectorySnapshot){
        require(page.complete)
        if(owner!=printer){clear();owner=printer}
        pages.remove(dir)
        if(page.size>20000 || page.pathLength>2_000_000)return
        pages[dir]=page
        while(pages.size>8 || pages.values.sumOf{it.size}>20000 || pages.values.sumOf{it.pathLength}>2_000_000)pages.remove(pages.keys.first())
    }
}
