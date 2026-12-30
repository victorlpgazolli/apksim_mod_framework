package com.google.android.gms

import android.os.Parcel
import android.util.Log
import com.apksim.shim.BindAction
import com.apksim.shim.BinderStub

@BindAction("com.google.android.gms.common.service.START")
class GmsCoreStubService : BinderStub("com.google.android.gms.common.internal.IGmsServiceBroker") {
    override fun onCall(code: Int, data: Parcel, reply: Parcel): Boolean {
        if (code == 1) {
            data.enforceInterface(descriptor)
            val clientVersion = data.readInt()
            val callingPkg = data.readString()
            Log.i("GMS_STUB", "onCall(code=1, clientVersion=$clientVersion, pkg=$callingPkg)")
            reply.writeNoException()
            reply.writeString("KOTLIN_STUB_GMS_OK(clientVersion=$clientVersion, pkg=$callingPkg, gms=243433000)")
            return true
        }
        return false
    }
}
