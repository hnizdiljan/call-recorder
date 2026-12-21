package cz.hnizdil.callrecorder.local;
oneway interface IAiReply {
    void finished(String error, boolean retryable);
}
