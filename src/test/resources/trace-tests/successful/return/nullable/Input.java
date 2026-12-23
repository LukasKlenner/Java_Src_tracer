class Input {

    /*@ normal_behavior
      @ requires true;
      @ ensures a == null && \result == null;
      @*/
    static /*@ nullable @*/ int[] copy(/*@ nullable @*/ int[] a) {
        if (a == null) {
            return null;
        }
        return new int[a.length];
    }

    public static void main(String[] args) {
        copy(null);
    }
}
