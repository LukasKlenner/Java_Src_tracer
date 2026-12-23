class Input {

    /*@ normal_behavior
      @ requires true;
      @ ensures x > 0 && \result;
      @*/
    static boolean isPositive(int x) {
        RuntimeException r = new ArithmeticException();
        try {
            if (x > 0) {
                throw r;
            }
        } catch (ArithmeticException e) {
            return true;
        }
        return false;
    }

    public static void main(String[] args) { isPositive(3); }
}
