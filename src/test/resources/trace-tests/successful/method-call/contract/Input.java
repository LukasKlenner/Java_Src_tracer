class Input {

    /*@ normal_behavior
      @ requires 0 <= n && n <= a.length;
      @ ensures \result.length == n;
      @ ensures (\forall int i; 0 <= i && i < n; \result[i] == a[i]);
      @*/
    static int[] first(int[] a, int n) {
        int[] b = new int[n];
        // has no body, so its contract is used
        System.arraycopy(a, 0, b, 0, n);
        return b;
    }

    public static void main(String[] args) { first(new int[] { 4, 5, 6 }, 2); }
}
