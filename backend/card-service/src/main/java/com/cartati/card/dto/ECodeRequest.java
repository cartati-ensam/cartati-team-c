package com.cartati.card.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;

/** CFL-167: the holder's e-code, 6 digits. Never logged: toString hides it. */
public record ECodeRequest(String code) {

    @JsonIgnore
    public String codeOrEmpty() {
        return code == null ? "" : code;
    }

    @Override
    public String toString() {
        return "ECodeRequest[code=******]";
    }
}
