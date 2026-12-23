// MutantBench programs/Insert.java (main renamed to insert, returns the array instead of printing it, other output removed; mutants are applied by import_mutantbench.py)

public class MBInsertImpl
{

    /*@ normal_behavior
      @ requires -128 <= number && number <= 127;
      @ ensures \result.length == 4;
      @ ensures number <= -14 ==> \result[0] == number && \result[1] == -14 && \result[2] == 6 && \result[3] == 28;
      @ ensures -14 < number && number <= 6 ==> \result[0] == -14 && \result[1] == number && \result[2] == 6 && \result[3] == 28;
      @ ensures 6 < number && number <= 28 ==> \result[0] == -14 && \result[1] == 6 && \result[2] == number && \result[3] == 28;
      @ ensures 28 < number ==> \result[0] == -14 && \result[1] == 6 && \result[2] == 28 && \result[3] == number;
      @*/
    public static int[] insert(int number)
    {
        int[] a = new int[] { -14, 6, 28, 0 };
        int mytemp1, mytemp2, end, i, j;
        end = a[2];
        if (number >= end) {
            a[3] = number;
        } else {
            for (i = 0; i < 3; i++) {
                if (a[i] > number) {
                    mytemp1 = a[i];
                    a[i] = number;
                    for (j = i + 1; j < 4; j++) {
                        mytemp2 = a[j];
                        a[j] = mytemp1;
                        mytemp1 = mytemp2;
                    }
                    break;
                }
            }
        }
        return a;
    }

}
