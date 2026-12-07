package headlink.protocol

/**
 * Códigos de comando (u16) del protocolo de espejo.
 *
 * El autoradio envía `REQ_*` y el teléfono responde con `RLY_*` (normalmente `REQ + 1`).
 * Fuente: `net.easyconn.carman.utils.Protocol` (CarbitLink 6.6.2). Certeza: 🔎 inferido.
 */
public object Command {
    public const val REQ_RV_CONFIG_CAPTURE: Int = 0x0010
    public const val RLY_RV_CONFIG_CAPTURE: Int = 0x0011
    public const val REQ_SCREEN_EVENT: Int = 0x0020
    public const val REQ_GET_VERSION: Int = 0x0030
    public const val RLY_GET_VERSION: Int = 0x0031
    public const val REQ_HEARTBEAT: Int = 0x0040
    public const val RLY_HEARTBEAT: Int = 0x0041
    public const val REQ_OPERATE_SCREEN: Int = 0x0050
    public const val RLY_OPERATE_SCREEN: Int = 0x0051
    public const val REQ_CONFIG_CAPTURE_EXTEND: Int = 0x0060
    public const val RLY_CONFIG_CAPTURE_EXTEND: Int = 0x0061
    public const val REQ_RV_DATA_START: Int = 0x0070
    public const val RLY_RV_DATA_START: Int = 0x0071
    public const val REQ_RV_DATA_NEXT: Int = 0x0072
    public const val REQ_START_H264: Int = 0x0080
    public const val RLY_START_H264: Int = 0x0081
    public const val REQ_H264_DATA: Int = 0x0082
    public const val REQ_START_MP4: Int = 0x0090
    public const val RLY_START_MP4: Int = 0x0091
    public const val REQ_MP4_DATA: Int = 0x0092
    public const val REQ_EXECUTE_SHELL: Int = 0x0110
    public const val RLY_EXECUTE_SHELL: Int = 0x0111
    public const val REQ_DISPLAY_SIZE: Int = 0x0300
    public const val RLY_DISPLAY_SIZE: Int = 0x0301

    // Respuestas de error.
    public const val RLY_ERROR_CMD: Int = 0x7F01
    public const val RLY_UN_SUPPORT: Int = 0x7F02
    public const val RLY_UN_AUTH: Int = 0x7F03
    public const val RLY_INVALID_CFG: Int = 0x7F04
    public const val RLY_INIT_FAILED: Int = 0x7F05
    public const val RLY_CANCEL: Int = 0x7F06

    private val names: Map<Int, String> = mapOf(
        REQ_RV_CONFIG_CAPTURE to "REQ_RV_CONFIG_CAPTURE",
        RLY_RV_CONFIG_CAPTURE to "RLY_RV_CONFIG_CAPTURE",
        REQ_SCREEN_EVENT to "REQ_SCREEN_EVENT",
        REQ_GET_VERSION to "REQ_GET_VERSION",
        RLY_GET_VERSION to "RLY_GET_VERSION",
        REQ_HEARTBEAT to "REQ_HEARTBEAT",
        RLY_HEARTBEAT to "RLY_HEARTBEAT",
        REQ_OPERATE_SCREEN to "REQ_OPERATE_SCREEN",
        RLY_OPERATE_SCREEN to "RLY_OPERATE_SCREEN",
        REQ_CONFIG_CAPTURE_EXTEND to "REQ_CONFIG_CAPTURE_EXTEND",
        RLY_CONFIG_CAPTURE_EXTEND to "RLY_CONFIG_CAPTURE_EXTEND",
        REQ_RV_DATA_START to "REQ_RV_DATA_START",
        RLY_RV_DATA_START to "RLY_RV_DATA_START",
        REQ_RV_DATA_NEXT to "REQ_RV_DATA_NEXT",
        REQ_START_H264 to "REQ_START_H264",
        RLY_START_H264 to "RLY_START_H264",
        REQ_H264_DATA to "REQ_H264_DATA",
        REQ_START_MP4 to "REQ_START_MP4",
        RLY_START_MP4 to "RLY_START_MP4",
        REQ_MP4_DATA to "REQ_MP4_DATA",
        REQ_EXECUTE_SHELL to "REQ_EXECUTE_SHELL",
        RLY_EXECUTE_SHELL to "RLY_EXECUTE_SHELL",
        REQ_DISPLAY_SIZE to "REQ_DISPLAY_SIZE",
        RLY_DISPLAY_SIZE to "RLY_DISPLAY_SIZE",
        RLY_ERROR_CMD to "RLY_ERROR_CMD",
        RLY_UN_SUPPORT to "RLY_UN_SUPPORT",
        RLY_UN_AUTH to "RLY_UN_AUTH",
        RLY_INVALID_CFG to "RLY_INVALID_CFG",
        RLY_INIT_FAILED to "RLY_INIT_FAILED",
        RLY_CANCEL to "RLY_CANCEL",
    )

    /** Nombre legible para logs, p. ej. `REQ_HEARTBEAT(0x0040)`. */
    public fun describe(command: Int): String =
        "${names[command] ?: "UNKNOWN"}(0x%04X)".format(command)
}
