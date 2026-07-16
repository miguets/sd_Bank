package com.fintech.common.gcp;

import com.google.api.core.ApiFuture;
import com.google.cloud.ServiceOptions;
import com.google.cloud.pubsub.v1.Publisher;
import com.google.protobuf.ByteString;
import com.google.pubsub.v1.PubsubMessage;
import com.google.pubsub.v1.TopicName;

import java.util.Map;

public final class PubSubUtil {
    private PubSubUtil(){}

    public static String projectId() {
        String p = ServiceOptions.getDefaultProjectId();
        if (p == null || p.isBlank()) throw new IllegalStateException("No projectId (set GOOGLE_CLOUD_PROJECT)");
        return p;
    }

    public static Publisher newPublisher(String topicId) throws Exception {
        TopicName topicName = TopicName.of(projectId(), topicId);
        return Publisher.newBuilder(topicName).build();
    }

    public static ApiFuture<String> publishJson(Publisher pub, String json, Map<String,String> attrs) {
        PubsubMessage.Builder b = PubsubMessage.newBuilder().setData(ByteString.copyFromUtf8(json));
        if (attrs != null) b.putAllAttributes(attrs);
        return pub.publish(b.build());
    }
}
