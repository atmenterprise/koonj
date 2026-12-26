package uk.appsthatmatter.koonj.server.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import uk.appsthatmatter.koonj.notification.NotificationEvent;
import uk.appsthatmatter.koonj.notification.NotificationOutbox;
import uk.appsthatmatter.koonj.notification.NotificationOutboxRepository;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class NotificationOutboxWriter {
    private static final Logger LOG = LoggerFactory.getLogger(NotificationOutboxWriter.class);
    private final NotificationOutboxRepository outbox;

    NotificationOutboxWriter(NotificationOutboxRepository outbox) {
        this.outbox = outbox;
    }

    @Transactional
    public void enqueue(NotificationEvent event) {
        record(event, null, null);
    }

    @Transactional
    public void test(UUID channelId, String actorId, String actorEmail) {
        var event = new NotificationEvent(NotificationEvent.Type.LARGE_BATCH_COMPLETED, "test", actorId, actorEmail,
                "Koonj channel test", Map.of("message", "This test was requested from notification settings."));
        record(event, channelId, null);
    }

    /** Sends an event straight to the given channels instead of through the alert rules. */
    @Transactional
    public void enqueue(NotificationEvent event, List<UUID> channelIds) {
        record(event, null, channelIds);
    }

    private void record(NotificationEvent event, UUID testChannelId, List<UUID> channelIds) {
        var row = new NotificationOutbox();
        row.setEvent(event);
        row.setTestChannelId(testChannelId);
        row.setChannelIds(channelIds);
        outbox.save(row);
        LOG.debug("Recorded notification outbox entry for {} (test: {})", event.type(), testChannelId != null);
    }
}
