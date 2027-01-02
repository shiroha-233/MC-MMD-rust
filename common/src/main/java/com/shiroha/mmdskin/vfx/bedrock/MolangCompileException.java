package com.shiroha.mmdskin.vfx.bedrock;

import com.shiroha.mmdskin.vfx.VfxDiagnostic;

/** Load-time compile failure for a restricted Molang expression, carrying its JSON field path. */
public final class MolangCompileException extends IllegalArgumentException {
    private final String fieldPath;
    private final VfxDiagnostic.Code code;

    public MolangCompileException(String fieldPath, VfxDiagnostic.Code code, String message) {
        super(message);
        this.fieldPath = fieldPath == null ? "expression" : fieldPath;
        this.code = code == null ? VfxDiagnostic.Code.BAD_SCHEMA : code;
    }

    public String fieldPath() {
        return fieldPath;
    }

    public VfxDiagnostic.Code code() {
        return code;
    }
}
