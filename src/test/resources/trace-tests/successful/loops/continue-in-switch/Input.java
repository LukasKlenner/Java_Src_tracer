class Input {
    public static void main(String[] args) {
        int i = 0;
        int sum = 0;
        for (i = 0; i < 2; i++) {
            switch (i) {
                case 0:
                    continue;
                default:
                    break;
            }
            sum += i;
        }
    }
}
