public class Input {

    /*@ normal_behavior
      @ ensures \result == (a == 1 ? 10 : a == 2 ? 20 : 0);
      @*/
    static int select(int a) {
        int x = 0;
        switch (a) {
            case 1:
                x = 10;
                break;
            case 2:
                x = 20;
        }
        return x;
    }

    public static void main(String[] args) {
        select(7);
    }
}
