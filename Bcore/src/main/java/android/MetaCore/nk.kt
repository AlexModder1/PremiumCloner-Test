package android.MetaCore

import android.os.Handler
import android.os.Looper
import top.niunaijun.blackbox.BlackBoxCore
import org.lsposed.lsparanoid.Obfuscate
import android.widget.Toast

@Obfuscate
class nk {

    companion object {
        // ✅ Always online / always activated
        @Volatile
        private var is_False: Boolean = true

        @JvmField
        @Volatile
        var Msg: String = "✅ Activated"

        const val PREFERENCE_NAME: String = "license_cache"
        var ActivationUrl: String = "https://api-box-pannel.vercel.app/api/connect"

        /**
         * ✅ ALWAYS returns true — no server check, no activation check, no expiry check
         */
        @JvmStatic
        fun getActivatedSdk(): Boolean {
            Msg = "✅ Activated"
            return true
        }

        @JvmStatic
        fun getServerMessage(): String {
            return Msg
        }

        @JvmStatic
        fun ismsg(msg: String?) {
            if (msg == null) return
            val ctx = BlackBoxCore.getContext() ?: return
            Handler(Looper.getMainLooper()).post {
                try {
                    Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                } catch (_: Exception) {}
            }
        }

        /**
         * ✅ Ignore any offline status — always keep online
         */
        @JvmStatic
        fun setHidden(status: String?) {
            is_False = true
            Msg = "✅ Activated"
        }

        @JvmStatic
        fun setHidden(value: Boolean) {
            is_False = true
            Msg = "✅ Activated"
        }

        /**
         * ✅ ALWAYS returns true
         */
        @JvmStatic
        fun GAH(): Boolean {
            return true
        }

        @JvmStatic
        fun getUrlHidden(): String {
            return ActivationUrl
        }

        @JvmStatic
        fun 获取接口地址(): String {
            return ActivationUrl
        }

        /**
         * ✅ ALWAYS returns true — all functions unlocked
         */
        @JvmStatic
        fun isSystemApp(): Boolean {
            Msg = "✅ Activated"
            return true
        }

        /**
         * ✅ Always valid — no expiry
         */
        @JvmStatic
        fun checkExpiryManually(): String {
            return "Valid (Lifetime)"
        }

        /**
         * ✅ Nothing to load — always active
         */
        @JvmStatic
        fun loadSavedStatus() {
            is_False = true
            Msg = "✅ Activated"
        }
    }
}