package adreno.turneler.client;

/** Read only on the client thread, alongside the corresponding section. */
public interface SectionRevision {
    int turneler$revision();
}
