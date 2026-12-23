public class Input {

    /*@ normal_behavior
      @ ensures \result == (a == 0 ? 10 : a == 1 ? 20 : 30);
      @*/
    static int select(int a) {
        int x = 0;
        switch (a + 1) {
            case 1:
                x = 10;
                break;
            case 2:
                x = 20;
                break;
            default:
                x = 30;
                break;
        }
        return x;
    }

    public static void main(String[] args) {
        select(1);
    }
}
