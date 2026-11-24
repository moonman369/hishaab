package in.moonman.hishaab.notify;

import in.moonman.hishaab.device.DeviceService;
import in.moonman.hishaab.device.DeviceService.PushTarget;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** R-036-5: one push to every non-revoked device that has an FCM token. */
@Service
public class PushService {

    private static final Logger log = LoggerFactory.getLogger(PushService.class);

    public record Delivery(boolean configured, int sent, int failed) {
    }

    private final PushSender sender;
    private final DeviceService devices;

    PushService(PushSender sender, DeviceService devices) {
        this.sender = sender;
        this.devices = devices;
    }

    /** One device failing never stops the others. */
    public Delivery sendToAll(String title, String body) {
        if (!sender.configured()) {
            return new Delivery(false, 0, 0);
        }
        int sent = 0;
        int failed = 0;
        for (PushTarget target : devices.pushTargets()) {
            try {
                if (sender.send(target.fcmToken(), title, body) == PushSender.Outcome.SENT) {
                    sent++;
                } else {
                    devices.dropFcmToken(target.deviceId(), target.fcmToken()); // app removed: not a failure
                    log.info("event=push_token_dropped deviceId={}", target.deviceId());
                }
            } catch (RuntimeException e) {
                failed++;
                log.warn("event=push_failed deviceId={} exception={}", target.deviceId(), e.getClass().getName());
            }
        }
        return new Delivery(true, sent, failed);
    }
}
