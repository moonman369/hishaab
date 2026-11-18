package in.moonman.hishaab.parse;

import in.moonman.hishaab.parse.ParsedMessage.AccountType;
import in.moonman.hishaab.parse.ParsedMessage.Bank;
import in.moonman.hishaab.parse.ParsedMessage.RecordType;
import in.moonman.hishaab.shared.Source;
import java.util.Optional;
import java.util.UUID;

/** Storage of parsed records (the parse module owns {@code parsed_record}). One record per raw message. */
public interface ParsedRecords {

    /** Stores the parse of one raw message; returns the new record's id. */
    UUID save(String rawMessageId, ParsedMessage parsed);

    /** Derived-data cleanup for reprocessing (R-015-7). */
    int deleteForRawMessage(String rawMessageId);

    int deleteAll();

    /** A stored record with what matching needs: its message's source and its template's bank/account type. */
    Optional<StoredRecord> find(UUID parsedRecordId);

    /**
     * @param bank        null for fund-house or LLM records
     * @param accountType null for fund-house or LLM records
     */
    record StoredRecord(UUID id, String rawMessageId, Source source, RecordType recordType, Bank bank,
                        AccountType accountType, ParsedFields fields) {
    }
}
