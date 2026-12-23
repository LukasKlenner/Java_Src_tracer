// MutantBench programs/BubbleSort.java (method body verbatim; mutants are applied by import_mutantbench.py)

public class MBBubbleSortImpl
{

    /*@ normal_behavior
      @ ensures (\forall int j; 0 <= j && j < data.length; (\num_of int i; 0 <= i && i < data.length; \old(data[i]) == data[j]) == (\num_of int i; 0 <= i && i < data.length; data[i] == data[j]));
      @ ensures (\forall int i; 0 <= i && i < data.length - 1; data[i] <= data[i + 1]);
      @*/
    public  void sort( int[] data )
    {
        for (int i = 0; i < data.length - 1; i++) {
            for (int j = data.length - 1; j > i; --j) {
                if (data[j] < data[j - 1]) {
                    int temp = data[j];
                    data[j] = data[j - 1];
                    data[j - 1] = temp;
                }
            }
        }
    }

}
