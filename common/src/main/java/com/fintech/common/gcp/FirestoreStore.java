package com.fintech.common.gcp;

import com.google.cloud.firestore.Firestore;
import com.google.cloud.firestore.FirestoreOptions;

public final class FirestoreStore {
    private FirestoreStore(){}

    private static volatile Firestore db;

    public static Firestore db() {
        if (db != null) return db;
        synchronized (FirestoreStore.class) {
            if (db == null) {
                db = FirestoreOptions.getDefaultInstance().getService();
            }
        }
        return db;
    }
}
