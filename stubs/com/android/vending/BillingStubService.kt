package com.android.vending

import android.os.Parcel
import android.util.Log
import com.apksim.shim.BindAction
import com.apksim.shim.BinderStub

@BindAction("com.android.vending.billing.InAppBillingService.BIND")
class BillingStubService : BinderStub("com.android.vending.billing.IInAppBillingService") {
    override fun onCall(code: Int, data: Parcel, reply: Parcel): Boolean {
        if (code == 1) {
            data.enforceInterface(descriptor)
            val apiVersion = data.readInt()
            val callingPkg = data.readString()
            Log.i("VENDING_STUB", "onCall(code=1, apiVersion=$apiVersion, pkg=$callingPkg)")
            reply.writeNoException()
            reply.writeString("KOTLIN_STUB_BILLING_OK(apiVersion=$apiVersion, pkg=$callingPkg, store=41.2.22)")
            return true
        }
        return false
    }
}
