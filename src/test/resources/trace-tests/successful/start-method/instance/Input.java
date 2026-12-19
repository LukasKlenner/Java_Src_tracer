public class Input {

    int abs(int x) {
        if (x < 0) {
            return -x;
        }
        return x;
    }

    public static void main(String[] args) {
        new Input().abs(-3);
    }
}
