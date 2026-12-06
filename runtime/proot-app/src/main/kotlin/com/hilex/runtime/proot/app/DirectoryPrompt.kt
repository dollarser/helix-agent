package com.hilex.runtime.proot.app

// Bash and Android mksh expand PS1 after each command. Only shell builtins inspect the logical PWD.
internal const val DIRECTORY_PROMPT =
    "\$(p=\$PWD; parent=\${p%/*}; if [ \"\$p\" = / ]; then :; elif [ \"\$p\" = \"\$HOME\" ]; then p='~'; " +
        "elif [ \"\${parent#/*/}\" = \"\$parent\" ]; then :; else p=…/\${parent##*/}/\${p##*/}; fi; " +
        "printf '%s' \"\$p\") \$ "

internal const val HOST_DIRECTORY_PROMPT = "host:$DIRECTORY_PROMPT"
