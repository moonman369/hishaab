package in.moonman.hishaab.ingest.web;

import in.moonman.hishaab.ingest.RawMessages;
import in.moonman.hishaab.ingest.RawMessages.RawView;
import in.moonman.hishaab.shared.ApiException;
import io.swagger.v3.oas.annotations.Operation;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** G1: the original message behind a review item or a transaction, exactly as stored. You only, never a device. */
@RestController
class RawMessageController {

    private final RawMessages messages;

    RawMessageController(RawMessages messages) {
        this.messages = messages;
    }

    @Operation(operationId = "getRawMessage")
    @GetMapping("/api/v1/raw-messages/{id}")
    RawView get(@PathVariable String id) {
        return messages.find(id).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "RAW_MESSAGE_NOT_FOUND", "message " + id + " not found"));
    }
}
