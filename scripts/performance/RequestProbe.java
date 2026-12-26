/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.mardexas.ai;

import java.util.Base64;
import java.util.List;
import perf.Probe;

public final class RequestProbe {
    public static void main(String[] args) {
        var messages = List.of(new ModelProtocol.Message("system", ModelProtocol.SYSTEM),
                new ModelProtocol.Message("user", "Text 🌍 <&>\n".repeat(1200)));
        String expected = ModelProtocol.request("test", messages);
        int size = Base64.getDecoder().decode(expected).length;
        Probe.measure("request_size", () -> ModelProtocol.requestBytes("test", messages, true),
                bytes -> Probe.require(bytes == size));
        Probe.measure("request_encode", () -> ModelProtocol.request("test", messages),
                encoded -> Probe.require(expected.equals(encoded)));
    }
}
