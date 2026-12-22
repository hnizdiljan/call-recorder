package cz.hnizdil.callrecorder.local;
import cz.hnizdil.callrecorder.local.IAiReply;
oneway interface IAiService {
    void execute(String token, IAiReply reply);
    void cancel(String token);
}
