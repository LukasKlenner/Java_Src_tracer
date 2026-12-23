class Input {
    int c = 1;
    int inc(int v) { return v + c; }

    /*@ normal_behavior
      @ requires true;
      @ ensures \result == (x > 3 || x < -3 ? (x < 0 ? -x : x) + c : 0);
      @*/
    int clip(int x) {
        // Math.abs is not traced: its ?: records nothing
        int y = Math.abs(x);
        if (y > 3) {
            return this.inc(y);
        }
        return 0;
    }

    public static void main(String[] args) { new Input().clip(-7); }
}
