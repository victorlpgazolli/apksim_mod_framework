package com.apksim.shim

import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.Parcel

abstract class BinderStub(val descriptor: String) : Binder() {

    override fun getInterfaceDescriptor(): String = descriptor

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (reply != null && onCall(code, data, reply)) {
            return true
        }
        return super.onTransact(code, data, reply, flags)
    }

    abstract fun onCall(code: Int, data: Parcel, reply: Parcel): Boolean

    open fun onBind(intent: Intent): IBinder = this

    open fun onUnbind() {}
}
