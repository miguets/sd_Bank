package com.fintech.common.util;

import java.math.BigDecimal;
import java.math.RoundingMode;

public final class MoneyUtil {
    private MoneyUtil(){}

    public static long mxToCents(Object amount) {
        if (amount == null) throw new IllegalArgumentException("amount requerido");
        try {
            BigDecimal bd = new BigDecimal(String.valueOf(amount));
            bd = bd.setScale(2, RoundingMode.HALF_UP);
            if (bd.signum() <= 0) throw new IllegalArgumentException("amount debe ser > 0");
            if (bd.compareTo(new BigDecimal("1000000000")) > 0) throw new IllegalArgumentException("amount demasiado grande");
            return bd.movePointRight(2).longValueExact();
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("amount inválido");
        }
    }

    public static String centsToMx(long cents) {
        BigDecimal bd = BigDecimal.valueOf(cents).movePointLeft(2);
        return bd.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}
