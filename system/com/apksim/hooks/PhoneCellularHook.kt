package com.apksim.hooks

import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.telephony.ServiceState
import android.util.Log
import com.apksim.controls.HookControls
import com.apksim.shim.SystemService
import com.apksim.shim.SystemServiceHook
import java.lang.reflect.Proxy

@SystemService("phone")
class PhoneCellularHook : SystemServiceHook() {

    override fun wrap(
        serviceName: String,
        origBinder: IBinder,
        origInterface: IInterface?
    ): IBinder? {
        return try {
            val ifaceClass = Class.forName("com.android.internal.telephony.ITelephony")
            val descriptor = "com.android.internal.telephony.ITelephony"
            val proxyRef = arrayOfNulls<IInterface>(1)
            val binder = object : Binder() {
                override fun getInterfaceDescriptor(): String = descriptor

                override fun queryLocalInterface(desc: String): IInterface? {
                    return if (desc == descriptor) proxyRef[0] else null
                }
            }
            proxyRef[0] = Proxy.newProxyInstance(
                ifaceClass.classLoader,
                arrayOf(ifaceClass)
            ) { _, method, args ->
                when (method.name) {
                    "asBinder" -> binder
                    "equals" -> args?.getOrNull(0) === proxyRef[0]
                    "hashCode" -> System.identityHashCode(proxyRef[0])
                    "toString" -> "PhoneCellularProxy"
                    else -> handle(method.name, method.returnType, args)
                }
            } as IInterface
            Log.i(TAG, "Installed ITelephony proxy on 'phone'")
            binder
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to install ITelephony proxy", t)
            null
        }
    }

    private fun handle(name: String, returnType: Class<*>, args: Array<out Any?>?): Any? {
        val c = HookControls.cellular()
        return when (name) {
            "getNetworkType", "getNetworkTypeForSubscriber",
            "getDataNetworkType", "getDataNetworkTypeForSubscriber" -> c.dataNetworkType
            "getVoiceNetworkType", "getVoiceNetworkTypeForSubscriber" -> c.voiceNetworkType
            "getCallState", "getCallStateForSubscription" -> 0
            "getDataState", "getDataStateForSubId" -> c.dataState
            "getSimState", "getSimStateForSubscription", "getSimStateForSlotIndex" -> 5
            "getNetworkOperator" -> c.operator
            "getSimOperator" -> c.simOperator
            "getNetworkOperatorName", "getNetworkOperatorNameForSubscriber" -> c.operatorName
            "getSimOperatorName", "getSimOperatorNameForSubscriber" -> c.simOperatorName
            "getPhoneType" -> 1
            "isVoiceCapable", "isDataCapable", "isRadioOn", "isRadioOnWithFeature" -> true
            "getServiceState", "getServiceStateForSlot", "getServiceStateForSubscriber" ->
                buildServiceState(c)
            "getSignalStrength", "getSignalStrengthForSubscriber" -> null
            "getDeviceId", "getDeviceIdForSubscriber", "getImei", "getImeiForSlot",
            "getMeid", "getSubscriberId", "getLine1Number", "getVoiceMailNumber" -> ""
            "isConcurrentVoiceAndDataAllowed" -> true
            else -> defaultReturn(returnType)
        }
    }

    private fun buildServiceState(c: HookControls.CellularCfg): ServiceState {
        val ss = ServiceState()
        ss.setState(c.voiceState)
        ss.setRoaming(c.roaming)
        ss.setOperatorName(c.operatorName, c.operatorName, c.operator)
        return ss
    }

    private fun defaultReturn(type: Class<*>): Any? = when (type) {
        Boolean::class.javaPrimitiveType, java.lang.Boolean::class.java -> false
        Int::class.javaPrimitiveType, Integer::class.java -> 0
        Long::class.javaPrimitiveType, java.lang.Long::class.java -> 0L
        Short::class.javaPrimitiveType -> 0.toShort()
        Byte::class.javaPrimitiveType -> 0.toByte()
        Float::class.javaPrimitiveType -> 0f
        Double::class.javaPrimitiveType -> 0.0
        Char::class.javaPrimitiveType -> ' '
        String::class.java -> ""
        else -> null
    }

    companion object {
        private const val TAG = "CELL_HOOK"
    }
}
