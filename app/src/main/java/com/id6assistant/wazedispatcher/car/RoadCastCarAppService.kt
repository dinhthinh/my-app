package com.id6assistant.wazedispatcher.car

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.R
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.id6assistant.wazedispatcher.service.DispatcherRepository

class RoadCastCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator {
        return if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(R.array.hosts_allowlist_sample)
                .build()
        }
    }

    override fun onCreateSession(): Session = RoadCastCarSession()
}

class RoadCastCarSession : Session(), DefaultLifecycleObserver {
    private var surfaceHost: CarSurfaceHost? = null

    init {
        lifecycle.addObserver(this)
    }

    override fun onCreateScreen(intent: Intent): Screen {
        DispatcherRepository.setCarWebUrl(CarWebSettings.loadUrl(carContext))
        val host = surfaceHost ?: CarSurfaceHost(carContext).also {
            it.register()
            surfaceHost = it
        }
        return RoadCastCarScreen(carContext, host)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        surfaceHost?.release()
        surfaceHost = null
    }
}
