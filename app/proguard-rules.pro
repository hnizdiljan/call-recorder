# Pomocníka přímého záznamu spouští příkaz app_process podle jména třídy, z kódu aplikace ho nevolá nic.
-keep class cz.hnizdil.callrecorder.direct.DirectHelper {
    public static void main(java.lang.String[]);
}
