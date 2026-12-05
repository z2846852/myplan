package com.z2846852.mykit

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/** Shared manual upload controls. This view does not read, send, or persist any data itself. */
class UploadActionBar(
    context:Context, private val accent:Int, private val surface:Int,
    private val textColor:Int, private val muted:Int,
    upload:()->Unit, details:()->Unit
):LinearLayout(context){
    private fun dp(value:Int)=(value*resources.displayMetrics.density).toInt()
    private fun shape(color:Int)=GradientDrawable().apply{setColor(color);cornerRadius=dp(10).toFloat()}
    private val spin=ProgressBar(context).apply{
        isIndeterminate=true;contentDescription="正在上传"
    }
    private val send=TextView(context).apply{
        gravity=Gravity.CENTER;textSize=14f;setTypeface(typeface,Typeface.BOLD)
        setPadding(dp(8),0,dp(8),0);minWidth=dp(52)
        isClickable=true;isFocusable=true
        setOnClickListener{upload()}
    }
    private val info=TextView(context).apply{
        text="!";textSize=18f;setTypeface(typeface,Typeface.BOLD);gravity=Gravity.CENTER
        isClickable=true;isFocusable=true
        setOnClickListener{details()}
    }
    init{
        orientation=HORIZONTAL;gravity=Gravity.CENTER_VERTICAL
        background=shape(surface)
        addView(info,LayoutParams(dp(48),dp(48)))
        addView(spin,LayoutParams(dp(16),dp(16)))
        addView(send,LayoutParams(-2,dp(48)))
        render(0,false)
    }
    @JvmOverloads
    fun render(pending:Int,busy:Boolean,failed:Boolean=false,alwaysDetails:Boolean=false){
        require(pending>=0)
        spin.visibility=if(busy)View.VISIBLE else View.GONE
        send.text=if(busy)"上传中" else if(pending>0)"上传 $pending" else "上传"
        send.contentDescription=if(busy)"正在上传" else "上传 $pending 条已选数据"
        send.isEnabled=!busy&&pending>0
        send.setTextColor(if(send.isEnabled)accent else muted)
        send.background=if(send.isEnabled)shape((accent and 0x00ffffff) or 0x26000000) else null
        info.isEnabled=alwaysDetails||pending>0
        info.setTextColor(if(pending==0&&!alwaysDetails)muted else if(failed)textColor else accent)
        info.contentDescription=if(alwaysDetails&&pending==0)"查看上传历史与同步设置" else if(failed)"查看 $pending 条待重试内容" else "预览 $pending 条待上传内容"
    }
}
