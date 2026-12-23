public class Input {

    /*@ normal_behavior
      @ ensures \result == (a == 'x' ? 10 : a == 'y' ? 20 : 30);
      @*/
    static int select(char a) {
        int x = 0;
        switch (a) {
            case 'x':
                x = 10;
                break;
            case 'y':
                x = 20;
                break;
            default:
                x = 30;
                break;
        }
        return x;
    }

    public static void main(String[] args) {
        select('y');
    }
}
