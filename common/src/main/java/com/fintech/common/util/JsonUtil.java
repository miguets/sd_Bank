package com.fintech.common.util;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

public final class JsonUtil {
    private JsonUtil(){}

    private static final Gson G = new GsonBuilder()
            .disableHtmlEscaping()
            .serializeNulls()
            .create();

    public static String toJson(Object o){
        return G.toJson(o);
    }

    public static <T> T fromJson(String json, Class<T> clazz){
        return G.fromJson(json, clazz);
    }
}
