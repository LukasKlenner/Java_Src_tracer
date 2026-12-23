class Input {
    public static void main(String[] args) {
        int i = 0;
        int sum = 0;
        do {
            i++;
            switch (i) {
                case 1:
                    sum += 1;
                    break;
                default:
                    sum += 2;
                    break;
            }
        } while (i < 2);
    }
}
