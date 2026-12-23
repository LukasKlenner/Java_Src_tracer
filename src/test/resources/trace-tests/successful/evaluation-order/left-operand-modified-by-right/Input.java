class Input {
    public static void main(String[] args) {
        int x = 3;
        int y = x * x++;
        if (y == 9) {
            x = 0;
        }
        x = 3;
        int z = x - (--x);
        if (z == 1) {
            x = 0;
        }
    }
}
