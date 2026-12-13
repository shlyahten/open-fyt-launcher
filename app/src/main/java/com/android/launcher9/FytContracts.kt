package com.android.launcher9

/**
 * Константы шины FYT com.syu.ms (CONTRACTS_EXTENDED.md, Этап 6).
 * AIDL: com.syu.ipc.IRemoteModule cmd/get/register + IModuleCallback.update (системный класс из framework.jar).
 */
object FytBus {
    const val PKG = "com.syu.ms"
    const val MAIN = "com.syu.ms.main"
    const val RADIO = "com.syu.ms.radio"
    const val BT = "com.syu.ms.bt"
    const val STEER = "com.syu.ms.steer"
}

object FytRadio {
    const val ACTION = FytBus.RADIO
    const val INDEX = 1

    object Cmd {
        const val NEXT_CHANNEL = 0
        const val PREV_CHANNEL = 1
        const val FREQ_UP = 3
        const val FREQ_DOWN = 4
        const val SEEK_UP = 5
        const val SEEK_DOWN = 6
        const val SELECT_CHANNEL = 7
        const val SAVE_CHANNEL = 8
        const val SCAN = 9
        const val SAVE = 10
        const val BAND = 11
        const val AREA = 12
        const val FREQ = 13
        const val SENSITIVITY = 14
        const val AUTO_SENSITIVITY = 15
        const val RDS_ENABLE = 16
        const val STEREO = 17
        const val LOC = 18
        const val RDS_TA_ENABLE = 19
        const val RDS_AF_ENABLE = 20
        const val RDS_PTY_ENABLE = 21
        const val SEARCH = 22
        const val SORT_TYPE = 23
        const val AIR_LINE = 24
        const val POWER_ON = 25
        const val SERVICE = 26
        const val RDS_TEXT = 27
        const val SET_MUTE = 32
        const val TRANSIT = 33
        const val RESET = 34
    }

    object Cb {
        const val BAND = 0
        const val FREQUENCY = 1
        const val AREA = 2
        const val STATION_ID = 3
        const val PRESET_FREQUENCY = 4
        const val PTY = 5
        const val RDS_AF_ENABLE = 6
        const val RDS_TA_STATE = 7
        const val RDS_TP_STATE = 8
        const val RDS_TA_ENABLE = 9
        const val RDS_TEXT = 13
        const val PRESET_NAME = 14
        const val RDS_ENABLE = 15
        const val RANGE = 16
        const val AM_SENSITIVITY = 17
        const val FM_SENSITIVITY = 18
        const val AUTO_SENSITIVITY = 19
        const val SCAN_ACTIVE = 20
        const val STEREO = 21
        const val SEARCH_ACTIVE = 22
        const val LOC = 23
        const val AIR_LINE = 25
        const val PS_NAME = 26
        const val ACTION_EVENT = 28
        const val AM_SUPPORT = 29
        const val STREAM_MUTE = 32
        const val AREA_SUPPORT = 35
    }

    object Band {
        const val AM1 = 0
        const val AM2 = 1
        const val FM1 = 65536
        const val FM2 = 65537
        const val FM3 = 65538
    }
}

object FytBt {
    const val ACTION = FytBus.BT
    const val INDEX = 2

    object Cmd {
        const val PLAY_PAUSE = 0
        const val NEXT = 1
        const val PREV = 2
        const val STOP = 3
        const val PLAY = 4
        const val PAUSE = 5
        const val KEY = 6
        const val DIAL = 7
        const val HANGUP = 8
        const val ANSWER = 9
        const val REDIAL = 10
        const val CALL_CONTROL = 11
        const val SET_NUMBER = 12
        const val RESET = 17
    }

    object Cb {
        const val DEVICE_NAME = 0
        const val LOCAL_NAME = 1
        const val TITLE = 6
        const val ARTIST = 7
        const val PHONE_NUMBER = 8
        const val PHONE_STATE = 9
        const val CALL_SECONDS = 12
        const val PLAY_STATE = 13
        const val BT_ADDRESS = 14
        const val BT_VERSION = 17
        const val DURATION_SEC = 20
        const val REMAIN_MS = 21
        const val ALBUM = 26
        const val POSITION = 28
        const val MIC_SENS_1 = 31
        const val MIC_SENS_2 = 32
        const val VOLUME = 33
        const val A2DP_STATE = 34
    }
}

object FytMain {
    const val ACTION = FytBus.MAIN
    const val INDEX = 0
    const val CMD_APP_ID = 0
    const val CB_APP_ID = 0
    const val CB_MEDIA_KEY = 37
    const val CB_SWC_CUSTOM = 60
    const val CB_CARLINK = 113

    object AppId {
        const val CARLINK = 0
        const val RADIO = 1
        const val BT_PHONE = 2
        const val BT_AUDIO = 3
        const val VIDEO = 4
        const val TV = 5
        const val ONLINE_RADIO = 6
        const val IPOD = 7
        const val MEDIA_USB1 = 8
        const val MEDIA_USB2 = 9
        const val DVR = 10
        const val SPECIAL = 15
    }
}

/** Аудио-модуль `com.syu.ms.sound` (index 4): громкость/MCU-маршрутизация. */
object FytSound {
    const val ACTION = "com.syu.ms.sound"
    const val INDEX = 4
    /** Диапазон громкости MCU (C2641e.f20708g). */
    const val MAX_VOLUME = 36

    object Cmd {
        /** 0..MAX_VOLUME — абсолютная громкость; -1/-2 — шаг вверх/вниз; -5 — mute. */
        const val VOLUME = 0
        /** 0/1 — выключить/включить mute, 2 — toggle. */
        const val MUTE = 7
    }

    object Cb {
        const val VOLUME = 2
        const val MUTE = 13
    }
}



