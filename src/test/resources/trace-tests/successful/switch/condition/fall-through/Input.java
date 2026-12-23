public class Input {

    /*@ normal_behavior
      @ ensures \result == (a == 1 ? 111 : a == 2 ? 110 : a == 3 ? 100 : 0);
      @*/
    static int select(int a) {
        int x = 0;
        switch (a) {
            case 1:
                x += 1;
            case 2:
                x += 10;
            case 3:
                x += 100;
                break;
            default:
                break;
        }
        return x;
    }

    public static void main(String[] args) {
        select(2);
    }
}
