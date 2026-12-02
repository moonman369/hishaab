import { space } from '@hishaab/tokens';
import { View } from 'react-native';
import { AppText } from '../../src/ui/AppText';
import { Card } from '../../src/ui/Card';

/** Placeholder until SPEC-M052 (transactions list + filters). */
export default function Transactions() {
  return (
    <View style={{ padding: space.l }}>
      <Card>
        <AppText variant="title">Transactions</AppText>
        <AppText tone="soft">The list with filters arrives in the next update.</AppText>
      </Card>
    </View>
  );
}
