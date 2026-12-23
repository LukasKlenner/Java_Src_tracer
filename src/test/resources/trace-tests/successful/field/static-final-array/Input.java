class Input {

    static final int[] A = new int[] { 5, 6 };
    static final int N = 2 + 3;

    /*@ normal_behavior
      @ requires A.length == 2 && A[0] == 5;
      @ ensures \result == (x > 0 ? 10 : 5);
      @*/
    static int get(int x) {
        if (x > 0) {
            return A[0] + N;
        }
        return N;
    }

    public static void main(String[] args) { get(3); }
}
