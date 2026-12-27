class Input {
    int f;
    static Input o;

    /*@ normal_behavior
      @ requires a != null && a.length == 2 && o != null;
      @ ensures \result == 2 * \old(a[0]) + 1 + 2 * \old(a[1]) + 2 + 4 * \old(o.f) - 6;
      @ ensures a[0] == \old(a[0]) + 1 && a[1] == \old(a[1]) + 1 && o.f == \old(o.f) - 2;
      @*/
    static int m(int[] a) {
        int x = a[0]++;
        int y = ++a[1];
        int z = o.f--;
        int w = --o.f;
        return x + a[0] + y + a[1] + z + o.f + w + o.f;
    }

    public static void main(String[] args) {
        o = new Input();
        o.f = 7;
        m(new int[] { 3, 5 });
    }
}
