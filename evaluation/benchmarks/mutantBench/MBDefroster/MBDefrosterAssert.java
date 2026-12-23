class MBDefroster {

    // input[0..1] are the flags and inputs of the controller, input[2..6] the counters (states allowed by the JML contract)
    public static void fuzzerTestOneInput(byte[] input) {
        if (input.length < 7) {
            return;
        }
        MBDefrosterImpl d = new MBDefrosterImpl();
        d.AU8 = new AU8_tp();
        d.AU8.We2_Clip15_OUT = input[0] & 1;
        d.AU8.We3_Clip15_ON = input[0] >> 1 & 1;
        d.AU8.We5_BE_HANDLING = input[0] >> 2 & 1;
        d.AU8.We6_BE_CONFIRM_ON = input[0] >> 3 & 1;
        d.AU8.We7_BE_LOSGELASSEN = input[0] >> 4 & 1;
        d.AU8.We8_BE_CONFIRM_OUT = input[0] >> 5 & 1;
        d.AU8.We9_DEF_OUT = input[0] >> 6 & 1;
        d.AU8.We11_BLINK_OUT = input[0] >> 7 & 1;
        d.AU8.We12_BLINK_ON = input[1] & 1;
        d.error_e = input[1] >> 1 & 1;
        d.confirmation_e = input[1] >> 2 & 1;
        d.Clip_15 = input[1] >> 3 & 1;
        d.ControlElement_DEF = input[1] >> 4 & 1;
        d.control_led = input[1] >> 5 & 1;
        d.request = input[1] >> 6 & 1;
        d.We1_BA_DEF_ev_ctr0 = (input[2] & 0xff) << 8 | (input[3] & 0xff);
        d.We1_BA_DEF_ev_ctr1 = (input[4] & 0xff) << 8 | (input[5] & 0xff);
        d.We1_BA_DEF_ev_ctr2 = input[6] == 0 ? 0 : input[6] > 0 ? 32767 : -32768;
        // the JML contract only requires that no exception is thrown
        d.main();
    }
}
