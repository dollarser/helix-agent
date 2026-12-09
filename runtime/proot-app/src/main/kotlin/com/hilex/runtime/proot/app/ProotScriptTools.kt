package com.hilex.runtime.proot.app

import com.hilex.runtime.proot.ipc.ProotToolBridgeEndpoint

/** Independent tiny SDKs. Credentials live only in the execution environment, never these files. */
internal object ProotScriptTools {
    fun bindings(nativeLibraryDir: String): List<String> {
        val python = "/usr/lib/python3.12/site-packages/hilex"
        val node = "/node_modules/hilex"
        // Bind the read-only parent too: Python must not pick up another Job's __pycache__.
        return listOf(
            "-b",
            "$nativeLibraryDir:$python",
            "-b",
            "$nativeLibraryDir/libhilex_sdk_python.so:$python/__init__.py",
            "-b",
            "$nativeLibraryDir:$node",
            "-b",
            "$nativeLibraryDir/libhilex_sdk_node.so:$node/index.mjs",
            "-b",
            "$nativeLibraryDir/libhilex_sdk_package.so:$node/package.json",
        )
    }

    fun configureEndpoint(
        endpoint: ProotToolBridgeEndpoint?,
        environment: MutableMap<String, String>,
        deadline: Long,
    ) {
        if (endpoint != null) {
            environment["HELIX_TOOLS_SOCKET"] = endpoint.socketName
            environment["HELIX_TOOLS_PROOF"] = endpoint.proof
            environment["HELIX_TOOLS_DEADLINE"] = deadline.toString()
        }
    }
}
