package in.moonman.hishaab.ingest;

/**
 * Published after a processing run that handled at least one message, and after every reprocess / rebuild;
 * outside any transaction. Until SPEC-036's scan exists, the balance check (SPEC-035) runs on it.
 */
public record ProcessingRunCompleted(int processed) {
}
