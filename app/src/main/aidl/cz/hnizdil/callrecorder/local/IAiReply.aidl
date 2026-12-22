package cz.hnizdil.callrecorder.local;

oneway interface IAiReply {
    /** Průběh přepisu (LocalRun jako JSON). */
    void progress(String run);
    /** Hotovo; error je null, když je výsledek v souboru. kind viz Failure. */
    void finished(String error, String kind);
}
