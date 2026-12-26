package com.clockstopper.deepparallax

import android.app.Activity
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.Color
import android.graphics.BitmapFactory
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.view.WindowInsets
import android.view.Gravity
import android.view.View
import android.widget.*
import android.text.TextUtils
import java.io.File
import java.io.FileOutputStream

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences("parallax", MODE_PRIVATE) }
    private val pickImage = 41
    private val bg = Color.rgb(8,7,11)
    private val panel = Color.rgb(18,12,19)
    private val red = Color.rgb(255,35,74)
    private val softRed = Color.rgb(255,105,125)
    private val muted = Color.rgb(184,160,169)
    private val white = Color.rgb(250,240,244)
    private lateinit var imagePreview: ImageView
    private lateinit var previewLabel: TextView
    private lateinit var make3dButton: Button
    private lateinit var statusLabel: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val scroll=ScrollView(this).apply { setBackgroundColor(bg);isFillViewport=true }
        val root=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;gravity=Gravity.CENTER_HORIZONTAL;setPadding(dp(18),dp(20),dp(18),dp(24));background=shape(panel,Color.rgb(90,17,39),1,20) }
        fun label(text:String,size:Float,color:Int)=TextView(this).apply { this.text=text;textSize=size;setTextColor(color);gravity=Gravity.CENTER;setPadding(dp(6),dp(8),dp(6),dp(8)) }

        root.addView(label("CLOCKSTOPPER",27f,softRed).apply { typeface=Typeface.create("sans-serif-black",Typeface.BOLD);letterSpacing=.13f })
        root.addView(label("D E E P   P A R A L L A X",11f,muted))
        root.addView(label("BRING YOUR PHOTO TO LIFE",16f,white).apply { typeface=Typeface.DEFAULT_BOLD })
        root.addView(label("Choose one photo. Clockstopper builds its depth automatically.",13f,muted))
        root.addView(button("＋   CHOOSE PHOTO") { launchPicker(pickImage) },buttonParams())

        previewLabel=label("YOUR PHOTO WILL APPEAR HERE",12f,softRed)
        root.addView(previewLabel)
        imagePreview=ImageView(this).apply {
            background=shape(Color.rgb(7,7,12),Color.rgb(115,24,48),1,14)
            scaleType=ImageView.ScaleType.FIT_CENTER
            adjustViewBounds=false
            setPadding(dp(4),dp(4),dp(4),dp(4))
        }
        root.addView(imagePreview,LinearLayout.LayoutParams(-1,dp(360)).apply { setMargins(0,dp(4),0,dp(8)) })
        restorePreview()

        make3dButton=button("✦   MAKE 3D") { make3d() }
        root.addView(make3dButton,buttonParams())
        statusLabel=label(currentStatus(),12f,muted)
        root.addView(statusLabel)
        root.addView(button("▶   PREVIEW / APPLY WALLPAPER") { openWallpaperPreview() },buttonParams())

        root.addView(label("MOVEMENT CONTROLS",12f,softRed).apply { typeface=Typeface.DEFAULT_BOLD })
        root.addView(settingSlider("DEPTH STRENGTH", "strength", 0, 100, 55),matchWrap())
        root.addView(settingSlider("TILT SENSITIVITY", "sensitivity", 0, 150, 100),matchWrap())
        root.addView(settingSlider("MOTION SPEED", "motion_speed", 20, 200, 100),matchWrap())
        val motion=Switch(this).apply {
            text="  TILT MOVEMENT";textSize=14f;typeface=Typeface.DEFAULT_BOLD;setTextColor(white)
            buttonTintList=android.content.res.ColorStateList.valueOf(red)
            isChecked=prefs.getBoolean("motion_enabled",true)
            setPadding(dp(8),dp(8),dp(8),dp(8))
            setOnCheckedChangeListener { _,v->prefs.edit().putBoolean("motion_enabled",v).apply() }
        }
        root.addView(motion,matchWrap())

        scroll.addView(root)
        // Android 15+ enforces edge-to-edge for targetSdk 35. Add the real system-bar
        // insets to the scroll content so the last control clears three-button nav.
        scroll.setOnApplyWindowInsetsListener { _, insets ->
            val bars = if (Build.VERSION.SDK_INT >= 30) {
                val systemBars = insets.getInsets(WindowInsets.Type.systemBars())
                systemBars.top to systemBars.bottom
            } else {
                insets.systemWindowInsetTop to insets.systemWindowInsetBottom
            }
            root.setPadding(dp(18), dp(20) + bars.first, dp(18), dp(24) + bars.second)
            insets
        }
        setContentView(scroll)
        scroll.requestApplyInsets()
        refreshStatus()
    }

    private fun make3d() {
        val imageText=prefs.getString("image_uri",null)
        if(imageText.isNullOrBlank()) {
            toast("Choose a photo first.")
            return
        }
        val imageUri=Uri.parse(imageText)
        make3dButton.isEnabled=false
        make3dButton.text="ANALYZING PHOTO..."
        statusLabel.text="Building depth locally on your phone. First run downloads the depth model."
        DepthEstimator.generate(this,imageUri) { result ->
            make3dButton.isEnabled=true
            result.onSuccess { map ->
                val file=File(filesDir,"clockstopper-depth-${System.currentTimeMillis()}.png")
                val saved=try { FileOutputStream(file).use { map.compress(android.graphics.Bitmap.CompressFormat.PNG,100,it) } } catch (_:Exception) { false }
                map.recycle()
                if(saved) {
                    prefs.edit().putString("depth_path",file.absolutePath).remove("depth_uri")
                        .remove("layer_paths").remove("layer_mask_paths").remove("layer_background_path").apply()
                    make3dButton.text="✦   MAKE 3D AGAIN"
                    statusLabel.text="DEPTH READY  •  OPEN PREVIEW TO APPLY"
                    toast("Your 3D depth scene is ready.")
                    openWallpaperPreview()
                } else {
                    make3dButton.text="✦   MAKE 3D"
                    statusLabel.text="Could not save the generated depth map."
                    toast("Could not save the depth map.")
                }
            }.onFailure { error ->
                make3dButton.text="✦   MAKE 3D"
                statusLabel.text="Depth generation could not finish."
                toast("3D creation failed: ${error.message ?: error.javaClass.simpleName}")
            }
        }
    }

    private fun currentStatus():String = when {
        prefs.getString("image_uri",null)==null -> "Choose a photo to get started."
        !prefs.getString("depth_path",null).isNullOrBlank() || !prefs.getString("depth_uri",null).isNullOrBlank() -> "Depth information is ready. Preview or make a new depth map."
        else -> "Photo selected. Tap MAKE 3D."
    }

    private fun refreshStatus() {
        if(::statusLabel.isInitialized) statusLabel.text=currentStatus()
        if(::make3dButton.isInitialized && prefs.getString("image_uri",null)!=null) {
            make3dButton.text=if(!prefs.getString("depth_path",null).isNullOrBlank() || !prefs.getString("depth_uri",null).isNullOrBlank()) "✦   MAKE 3D AGAIN" else "✦   MAKE 3D"
        }
    }

    private fun restorePreview() {
        val path=prefs.getString("image_path",null)
        if(!path.isNullOrBlank()) {
            val bitmap=BitmapFactory.decodeFile(path)
            if(bitmap!=null) {
                imagePreview.setImageBitmap(bitmap)
                previewLabel.text="YOUR SELECTED PHOTO"
                return
            }
        }
        previewLabel.text="YOUR PHOTO WILL APPEAR HERE"
    }

    private fun openWallpaperPreview() {
        val component=ComponentName(this,ParallaxWallpaperService::class.java)
        val direct=Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).apply {
            putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,component)
        }
        try { startActivity(direct) }
        catch (_:ActivityNotFoundException) {
            try { startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER));toast("Choose Clockstopper from the live wallpaper list.") }
            catch (_:Exception) { try { startActivity(Intent(Intent.ACTION_SET_WALLPAPER)) } catch (e:Exception) { toast("Android could not open wallpaper settings: ${e.javaClass.simpleName}") } }
        } catch (e:Exception) { toast("Preview launch failed: ${e.javaClass.simpleName}") }
    }

    private fun launchPicker(request:Int) {
        val intent=Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE);type="image/*"
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        startActivityForResult(intent,request)
    }

    @Deprecated("Deprecated by Android, retained for compatibility")
    override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        if(resultCode!=RESULT_OK || requestCode!=pickImage) return
        val uri=data?.data ?: return
        try {
            contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_:SecurityException) {}
        try {
            val imageFile=File(filesDir,"clockstopper-photo-${System.currentTimeMillis()}.jpg")
            val copied=contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(imageFile).use { output -> input.copyTo(output) }
                true
            } ?: false
            if(!copied || !imageFile.exists() || imageFile.length()==0L) {
                toast("Could not prepare that photo. Please choose another.")
                return
            }
            val old=prefs.getString("image_path",null)
            prefs.edit().putString("image_uri",uri.toString()).putString("image_path",imageFile.absolutePath)
                .remove("depth_path").remove("depth_uri")
                .remove("layer_paths").remove("layer_mask_paths").remove("layer_background_path").apply()
            if(!old.isNullOrBlank() && old!=imageFile.absolutePath) File(old).delete()
            imagePreview.setImageBitmap(BitmapFactory.decodeFile(imageFile.absolutePath))
            previewLabel.text="YOUR SELECTED PHOTO"
            refreshStatus()
        } catch(e:Exception) {
            toast("Photo could not be prepared: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun button(text:String,action:()->Unit)=Button(this).apply {
        this.text=text;isAllCaps=false;textSize=12f;maxLines=1;ellipsize=TextUtils.TruncateAt.END
        includeFontPadding=false;letterSpacing=.01f;typeface=Typeface.DEFAULT_BOLD
        setTextColor(white);background=shape(Color.rgb(67,9,27),red,2,13)
        setPadding(dp(6),dp(8),dp(6),dp(8));setOnClickListener { action() }
    }

    private fun settingSlider(title:String,key:String,min:Int,max:Int,default:Int):LinearLayout {
        val group=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL;setPadding(dp(4),dp(3),dp(4),dp(3)) }
        val value=TextView(this).apply { text=title;setTextColor(softRed);textSize=12f;gravity=Gravity.CENTER }
        val bar=SeekBar(this).apply {
            this.max=max-min
            progress=(prefs.getInt(key,default).coerceIn(min,max)-min)
            progressTintList=android.content.res.ColorStateList.valueOf(red)
            thumbTintList=android.content.res.ColorStateList.valueOf(softRed)
            setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s:SeekBar?,v:Int,from:Boolean) {
                    val actual=v+min
                    prefs.edit().putInt(key,actual).apply()
                    value.text=title+"  •  "+String.format("%.2f",actual/100f)
                }
                override fun onStartTrackingTouch(s:SeekBar?) {}
                override fun onStopTrackingTouch(s:SeekBar?) {}
            })
        }
        value.text=title+"  •  "+String.format("%.2f",(bar.progress+min)/100f)
        group.addView(value,matchWrap());group.addView(bar,matchWrap())
        return group
    }

    private fun toast(message:String) { Toast.makeText(this,message,Toast.LENGTH_LONG).show() }
    private fun shape(fill:Int,stroke:Int,width:Int,radius:Int)=GradientDrawable().apply { setColor(fill);cornerRadius=dp(radius).toFloat();setStroke(dp(width),stroke) }
    private fun dp(v:Int)=(v*resources.displayMetrics.density).toInt()
    private fun matchWrap()=LinearLayout.LayoutParams(-1,-2)
    private fun buttonParams(secondary:Boolean=false)=LinearLayout.LayoutParams(-1,dp(if(secondary)48 else 54)).apply { setMargins(0,dp(5),0,dp(5)) }
}
