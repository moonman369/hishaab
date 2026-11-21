package in.moonman.hishaab.query;

import in.moonman.hishaab.shared.TimeConfig;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;

/** Writes a time in IST with its offset ({@code 2026-11-17T21:42:00+05:30}), as SPEC-040's response shows. */
public class IstDateTimeSerializer extends ValueSerializer<OffsetDateTime> {

    @Override
    public void serialize(OffsetDateTime value, JsonGenerator gen, SerializationContext ctxt) {
        gen.writeString(value.atZoneSameInstant(TimeConfig.IST).toOffsetDateTime()
                .format(DateTimeFormatter.ISO_OFFSET_DATE_TIME));
    }
}
