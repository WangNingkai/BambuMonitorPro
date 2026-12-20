package com.daxiaamu.bambumonitor

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import com.google.android.filament.*
import com.google.android.filament.Material as FilamentMaterial
import com.google.android.filament.VertexBuffer.VertexAttribute.*
import com.google.android.filament.VertexBuffer.AttributeType.*
import java.io.Closeable
import java.nio.ByteBuffer
import kotlin.math.*
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive

// Owned by one worker thread. Render on demand only, including on the home
// screen: a stationary plate should not keep submitting frames to the GPU.
internal class FilamentPreview private constructor(private val engine:Engine,private val vertexBudget:Int):Closeable {
    companion object {
        fun open(vertexBudget:Int):FilamentPreview {
            Filament.init()
            val engine=Engine.create(Engine.Backend.OPENGL)
            return try{ FilamentPreview(engine,vertexBudget) }catch(t:Throwable){engine.destroy();throw t}
        }
    }
    private val entities=EntityManager.get()
    private val scene=engine.createScene()
    private val renderer=engine.createRenderer()
    private val view=engine.createView()
    private val cameraId=entities.create()
    private val camera=engine.createCamera(cameraId)
    private val sun=entities.create()
    private val manager=engine.renderableManager
    private var environment:IndirectLight?=null
    private var material:FilamentMaterial?=null
    private var indices:IndexBuffer?=null
    private var swap:SwapChain?=null
    private var width=0
    private var height=0
    private var pixels:ByteBuffer?=null
    private lateinit var mesh:PrintGeometry
    private class Batch(val id:Int,val vertices:VertexBuffer,val first:Int,val count:Int)
    private val batches=ArrayList<Batch>()

    fun configure(paths:Extrusions,palette:IntArray,shader:ByteArray){
        source=paths
        colors=palette
        val bytes=ByteBuffer.allocateDirect(shader.size).apply{put(shader);flip()}
        val polymer=FilamentMaterial.Builder().payload(bytes,shader.size).build(engine)
        material=polymer
        LightManager.Builder(LightManager.Type.DIRECTIONAL).color(1f,.98f,.95f)
            .direction(.42f,.19f,-.9f).intensity(79_000f).castShadows(true)
            .shadowOptions(LightManager.ShadowOptions().apply{
                mapSize=1024;constantBias=.0006f;normalBias=.8f
            }).build(engine,sun)
        scene.addEntity(sun)
        val ambient=IndirectLight.Builder().irradiance(1,floatArrayOf(.83f,.93f,1f))
            .intensity(12_000f).build(engine)
        environment=ambient
        scene.indirectLight=ambient
        camera.setExposure(16f,1f/125f,100f)
        view.scene=scene
        view.camera=camera
        view.blendMode=View.BlendMode.TRANSLUCENT
        view.setShadowType(View.ShadowType.PCF)
        view.antiAliasing=View.AntiAliasing.FXAA
        renderer.clearOptions=Renderer.ClearOptions().apply{
            clear=true;clearColor=floatArrayOf(0f,0f,0f,0f)
        }
    }

    private lateinit var source:Extrusions
    private lateinit var colors:IntArray
    private var uploadedLevel:Int?=null

    private fun releaseBuffers(){
        for(batch in batches){
            scene.removeEntity(batch.id)
            engine.destroyEntity(batch.id)
            entities.destroy(batch.id)
            engine.destroyVertexBuffer(batch.vertices)
        }
        indices?.let{engine.destroyIndexBuffer(it)}
        batches.clear()
        indices=null
    }

    private fun uploadLevel(level:Int,job:Job?){
        if(level==uploadedLevel)return
        releaseBuffers()
        mesh=source.geometry()
        mesh.compact(level)
        job?.ensureActive()
        check(mesh.vertexBytes<=vertexBudget){"Plate exceeds vertex budget"}
        val n=min(mesh.count,PrintGeometry.BATCH)
        val ib=IndexBuffer.Builder().indexCount(n*36)
            .bufferType(IndexBuffer.Builder.IndexType.USHORT).build(engine)
        indices=ib
        ib.setBuffer(engine,PrintGeometry.indices(n))
        for(i in 0 until mesh.count step PrintGeometry.BATCH){
            job?.ensureActive()
            val count=min(mesh.count-i,PrintGeometry.BATCH)
            val data=mesh.vertices(i,count,colors)
            val vb=VertexBuffer.Builder().vertexCount(count*8).bufferCount(1)
                .attribute(POSITION,0,SHORT4,0,16).normalized(POSITION)
                .attribute(TANGENTS,0,BYTE4,8,16).normalized(TANGENTS)
                .attribute(COLOR,0,UBYTE4,12,16).normalized(COLOR).build(engine)
            val id=entities.create()
            batches.add(Batch(id,vb,i,count))
            vb.setBufferAt(engine,0,data)
            RenderableManager.Builder(1).boundingBox(Box(0f,0f,0f,1f,1f,1f))
                .geometry(0,RenderableManager.PrimitiveType.TRIANGLES,vb,ib,0,count*36)
                .material(0,material!!.defaultInstance).castShadows(true).receiveShadows(true)
                .build(engine,id)
            scene.addEntity(id)
        }
        uploadedLevel=level
    }

    private fun resize(w:Int,h:Int){
        if(w==width && h==height)return
        swap?.let{engine.destroySwapChain(it)}
        swap=null
        swap=engine.createSwapChain(w,h,SwapChainFlags.CONFIG_READABLE or SwapChainFlags.CONFIG_TRANSPARENT)
        view.viewport=Viewport(0,0,w,h)
        view.setShadowingEnabled(h>420)
        view.ambientOcclusionOptions=View.AmbientOcclusionOptions().apply{
            enabled=h>420;radius=.085f;bias=.0015f;intensity=1.15f;power=1.15f;resolution=1f
        }
        view.multiSampleAntiAliasingOptions=View.MultiSampleAntiAliasingOptions().apply{
            enabled=h>420;sampleCount=2
        }
        pixels=ByteBuffer.allocateDirect(w*h*4)
        width=w;height=h
    }

    private fun draw(start:Int,end:Int):Bitmap {
        for(batch in batches){
            val from=max(0,start-batch.first)
            val until=min(batch.count,end-batch.first)
            val instance=manager.getInstance(batch.id)
            manager.setLayerMask(instance,1,if(from<until)1 else 0)
            if(from<until)manager.setGeometryAt(instance,0,RenderableManager.PrimitiveType.TRIANGLES,
                batch.vertices,indices!!,from*36,(until-from)*36)
        }
        val target=pixels!!
        target.clear()
        check(renderer.beginFrame(swap!!,System.nanoTime()))
        try {
            renderer.render(view)
            renderer.readPixels(0,0,width,height,
                Texture.PixelBufferDescriptor(target,Texture.Format.RGBA,Texture.Type.UBYTE))
        }finally{renderer.endFrame()}
        engine.flushAndWait()
        target.rewind()
        return Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888).apply{copyPixelsFromBuffer(target)}
    }

    fun render(w:Int,h:Int,yaw:Float,pitch:Float,level:Int,zoom:Float,fitWidth:Int,job:Job?=null):Bitmap {
        uploadLevel(level,job)
        resize(w,h)
        val a=cos(yaw.toDouble());val b=sin(yaw.toDouble())
        val c=cos(pitch.toDouble());val d=sin(pitch.toDouble())
        val u=mesh.unitsPerPixel(fitWidth,h,yaw,pitch,zoom)*.5
        camera.setProjection(Camera.Projection.ORTHO,-w*u,w*u,-h*u,h*u,.1,8.0)
        camera.lookAt(4*b*c,-4*a*c,4*d,0.0,0.0,0.0,-b*d,a*d,c)
        val done=mesh.printed(level)
        if(done==mesh.count)return draw(0,done)
        // A transparent upper layer must never obscure an already printed
        // wall. Draw the two disjoint ranges with independent depth buffers.
        val result=if(done>0)draw(0,done) else Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        val future=draw(done,mesh.count)
        val paint=Paint().apply{
            xfermode=PorterDuffXfermode(PorterDuff.Mode.DST_OVER)
            colorFilter=ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                .14f,.48f,.08f,0f,36f, .14f,.48f,.08f,0f,50f,
                .14f,.48f,.08f,0f,60f, 0f,0f,0f,.53f,0f)))
        }
        Canvas(result).drawBitmap(future,0f,0f,paint)
        future.recycle()
        return result
    }

    override fun close(){
        engine.destroyView(view)
        engine.destroyRenderer(renderer)
        swap?.let{engine.destroySwapChain(it)}
        releaseBuffers()
        engine.destroyScene(scene)
        material?.let{engine.destroyMaterial(it)}
        environment?.let{engine.destroyIndirectLight(it)}
        engine.destroyEntity(sun);entities.destroy(sun)
        engine.destroyCameraComponent(cameraId);entities.destroy(cameraId)
        engine.destroy()
    }
}
